# Method Resolution via JavaParser Symbol Solver

**Date:** 2026-06-25  
**Status:** Approved

## Problem

`JavaParserService.parseMethod()` currently records method calls as `UnresolvedCall(scopeTypeFqn, methodName)`, where `scopeTypeFqn` is produced by passing the raw scope expression (a variable name such as `userService`) through `resolveType()`. That function looks up type names in the import map — not variable names — so it falls through to `packageName + "." + variableName`, producing a wrong FQN (e.g., `com.example.userService` instead of `com.example.UserService`).

Consequence: Phase 5 of `JavaIndexingService.writeToNeo4j()` does a `methodLookup.get(targetClassFqn)` that always misses for same-package calls (no import → wrong FQN), so no `CALLS` edges are created even when caller and callee are in the same directory.

## Solution

Integrate JavaParser's `JavaSymbolSolver` into the indexing pipeline. The solver is configured once per indexing run with all available type sources, then attached to a `JavaParser` instance that is passed into `JavaParserService`. Inside `parseMethod()`, each `MethodCallExpr` is resolved via `call.resolve()` to obtain the exact declaring-type FQN. Resolution failures fall back to the existing heuristic and emit a `WARN` log.

## Architecture

```
JavaIndexingService.indexAsync(path)
  │
  ├─ detectSourceRoots(path)        → List<Path>
  ├─ detectClassDirectories(path)   → List<Path>
  ├─ buildTypeSolver(...)           → CombinedTypeSolver
  ├─ new JavaParser(ParserConfiguration with JavaSymbolSolver)
  │
  └─ for each .java file:
       JavaParserService.parseFile(file, parser)
         └─ for each MethodCallExpr:
              call.resolve() → ResolvedMethodDeclaration
                → declaringType().getQualifiedName() = exact target class FQN
              on failure: warn + existing heuristic fallback
```

## Dependency Change

Add to `build.gradle` (same version as the existing `javaparser-core` entry):

```groovy
implementation 'com.github.javaparser:javaparser-symbol-solver-core:3.27.0'
```

## Source Root Detection

`JavaIndexingService` checks the following paths before building the solver. All that exist on disk are added as `JavaParserTypeSolver` sources:

1. `{root}/src/main/java`
2. `{root}/src/test/java`
3. `{root}` itself (fallback for flat layouts)

## Compiled Class Directory Detection

The following directories are checked. Each that exists is added via `ClassLoaderTypeSolver` backed by a `URLClassLoader`. Directories that fail to load emit a `WARN` and are skipped:

1. `{root}/build/classes/java/main` (Gradle)
2. `{root}/build/classes/java/test`
3. `{root}/target/classes` (Maven)
4. `{root}/target/test-classes`
5. `{root}/out/production/classes` (IntelliJ)

`ReflectionTypeSolver(false)` is always added — it resolves JDK and runtime classpath types without throwing on missing classes.

## Model Change: `JavaMethodNode`

`UnresolvedCall` is renamed to `MethodCall` and the field renamed from `unresolvedCalls` to `calls`:

```java
// before
public record UnresolvedCall(String scopeTypeFqn, String methodName) {}
private List<UnresolvedCall> unresolvedCalls = new ArrayList<>();

// after
public record MethodCall(String targetClassFqn, String methodName) {}
private List<MethodCall> calls = new ArrayList<>();
```

`targetClassFqn` holds either the Symbol Solver-confirmed declaring type FQN or the best-effort heuristic result on fallback. Both are usable for Phase 5 lookup — there is no stored distinction between resolved and fallback entries.

## `JavaParserService` Changes

### Signature change

```java
// before
public List<JavaClassNode> parseFile(File file)

// after
public List<JavaClassNode> parseFile(File file, JavaParser parser)
```

Existing test callers pass `new JavaParser()` (no solver) to preserve current behavior.

### Resolution logic in `parseMethod()`

For each `MethodCallExpr`:

```
1. call.resolve() → ResolvedMethodDeclaration
   targetClassFqn = resolved.declaringType().getQualifiedName()
   → add MethodCall(targetClassFqn, methodName)

2. On UnsolvedSymbolException or UnsupportedOperationException:
   log.warn("Could not resolve call {}.{}(): {}", scope, methodName, message)
   fallback: existing resolveType(scope.toString(), importMap, packageName) heuristic
   → add MethodCall(fallbackFqn, methodName)
```

The `resolveType` heuristic is retained as-is for the fallback path. No heuristic is removed.

## `JavaIndexingService` Changes

### Before the parsing loop

```java
List<Path> sourceRoots = detectSourceRoots(path);
List<Path> classDirs   = detectClassDirectories(path);
TypeSolver typeSolver  = buildTypeSolver(sourceRoots, classDirs);
ParserConfiguration config = new ParserConfiguration()
    .setSymbolResolver(new JavaSymbolSolver(typeSolver));
JavaParser parser = new JavaParser(config);
```

The `parser` instance is passed to every `javaParserService.parseFile(file, parser)` call within the indexing loop. One solver instance covers the whole run.

### Phase 5 — CALLS edges

Unchanged in structure. Reads `method.getCalls()` instead of `method.getUnresolvedCalls()`. Uses `call.targetClassFqn()` directly. The `methodLookup` map and the edge-creation Cypher are identical to today.

## Error Handling

- Symbol resolution failures: `WARN` log per call site, fallback heuristic used, no exception propagated.
- Class directory load failure: `WARN` log, directory skipped, indexing continues.
- Performance: not a constraint — resolution may be slow on large codebases; this is acceptable.

## Testing

- All existing tests update their `parseFile(file)` calls to `parseFile(file, new JavaParser())`.
- `parseFile_methodCallSameClass_capturedAsUnresolvedCall` renames its assertion from `unresolvedCalls` / `scopeTypeFqn` to `calls` / `targetClassFqn` — expected value `"this"` is unchanged (same-class calls still produce `"this"` via the fallback path when no solver is configured).
- New test: two classes in the same package (`OrderService` calls `UserService.save()`), configured with a `JavaParserTypeSolver` on the temp directory, assert that the `MethodCall` on `OrderService.process()` has `targetClassFqn = "com.example.UserService"`.
- New test: `detectSourceRoots` and `detectClassDirectories` return the correct paths for a standard Gradle layout.
