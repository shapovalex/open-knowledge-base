# Method Resolution via JavaParser Symbol Solver — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Replace best-effort variable-name heuristics with JavaParser's Symbol Solver so that `CALLS` edges are created correctly for same-package and cross-package method calls.

**Architecture:** `JavaIndexingService` builds a `CombinedTypeSolver` once per run (source roots + compiled class dirs + JVM reflection), attaches it to a `JavaParser` instance via `ParserConfiguration`, and passes that parser to `JavaParserService.parseFile()`. Inside `parseMethod()`, each `MethodCallExpr` is resolved via `call.resolve()` → `declaringType().getQualifiedName()`; resolution failures fall back to the existing heuristic and emit a `WARN` log.

**Tech Stack:** Java 25, Spring Boot 4.1.0, JavaParser 3.27.0, `javaparser-symbol-solver-core:3.27.0`, Neo4j, JUnit 5, AssertJ

## Global Constraints

- JavaParser version: `3.27.0` (must match `javaparser-core` already in `build.gradle`)
- Never remove the heuristic fallback in `resolveType()` — it remains the fallback path on resolution failure
- All resolution failures emit `log.warn(...)` — never silently swallowed, never thrown
- Performance is not a constraint — slow resolution is acceptable
- Tests use `@TempDir` and write `.java` files to disk; no mocking of the parser

---

## File Map

| File | Action | Responsibility |
|---|---|---|
| `build.gradle` | Modify | Add symbol-solver dependency |
| `src/main/java/.../model/JavaMethodNode.java` | Modify | Rename `UnresolvedCall` → `MethodCall`, `unresolvedCalls` → `calls` |
| `src/main/java/.../service/JavaParserService.java` | Modify | Accept `JavaParser` param, resolve calls via Symbol Solver with fallback |
| `src/main/java/.../service/JavaIndexingService.java` | Modify | Add detection helpers, build `CombinedTypeSolver`, pass parser to `parseFile` |
| `src/test/java/.../service/JavaParserServiceTest.java` | Modify | Update all `parseFile` call sites, update renamed-record assertion, add same-package resolution test |

---

### Task 1: Add dependency + rename `UnresolvedCall` → `MethodCall`

Pure mechanical change — no behavior change, all existing tests must still pass after.

**Files:**
- Modify: `build.gradle`
- Modify: `src/main/java/com/oshapovalov/openknowledgebase/model/JavaMethodNode.java`
- Modify: `src/main/java/com/oshapovalov/openknowledgebase/service/JavaParserService.java` (two lines in `parseMethod`)
- Modify: `src/main/java/com/oshapovalov/openknowledgebase/service/JavaIndexingService.java` (Phase 5 loop)
- Modify: `src/test/java/com/oshapovalov/openknowledgebase/service/JavaParserServiceTest.java` (one assertion)

**Interfaces:**
- Produces: `JavaMethodNode.MethodCall(String targetClassFqn, String methodName)` record and `List<MethodCall> calls` field — used by all subsequent tasks

- [ ] **Step 1: Add the dependency to `build.gradle`**

Open `build.gradle`. After the existing `javaparser-core` line, add:

```groovy
implementation 'com.github.javaparser:javaparser-core:3.27.0'
implementation 'com.github.javaparser:javaparser-symbol-solver-core:3.27.0'
```

(Keep the existing `javaparser-core` entry as-is — both lines are fine to have.)

- [ ] **Step 2: Rename the record and field in `JavaMethodNode.java`**

Replace the entire file content with:

```java
package com.oshapovalov.openknowledgebase.model;

import lombok.Data;
import java.util.ArrayList;
import java.util.List;

@Data
public class JavaMethodNode {
    private String id;            // classFqn#signature
    private String name;
    private String signature;     // name(ParamType1,ParamType2)
    private String modifiers;     // space-separated, e.g. "public static"
    private String sourceCode;
    private String declaringClassFqn;

    private String returnTypeFqn;             // null for void or unresolvable
    private List<ParameterRef> parameters = new ArrayList<>();
    private List<String> exceptionFqns = new ArrayList<>();
    private List<String> annotationFqns = new ArrayList<>();
    private List<MethodCall> calls = new ArrayList<>();

    public record ParameterRef(String typeFqn, String paramName, int position) {}

    // targetClassFqn: Symbol Solver-confirmed FQN of the declaring type,
    //                 or heuristic best-effort on fallback; "this" for same-class calls
    public record MethodCall(String targetClassFqn, String methodName) {}

    public static String buildId(String classFqn, String signature) {
        return classFqn + "#" + signature;
    }
}
```

- [ ] **Step 3: Update `JavaParserService.parseMethod()` — two lines only**

In `src/main/java/com/oshapovalov/openknowledgebase/service/JavaParserService.java`, find the `findAll(MethodCallExpr.class)` block (lines 138–144). Replace it with:

```java
        decl.findAll(MethodCallExpr.class).forEach(call -> {
            String scopeFqn = call.getScope()
                .map(scope -> resolveType(scope.toString(), importMap, packageName))
                .orElse("this");
            node.getCalls().add(
                new JavaMethodNode.MethodCall(scopeFqn, call.getNameAsString()));
        });
```

(The logic is identical to before — only the type name changed from `UnresolvedCall` to `MethodCall` and the field from `unresolvedCalls` to `calls`.)

- [ ] **Step 4: Update `JavaIndexingService` Phase 5 — field and accessor names only**

In `src/main/java/com/oshapovalov/openknowledgebase/service/JavaIndexingService.java`, find the Phase 5 loop (around line 307). Change:

```java
// BEFORE
for (JavaMethodNode.UnresolvedCall call : method.getUnresolvedCalls()) {
    String targetClassFqn = "this".equals(call.scopeTypeFqn())
        ? cls.getFullyQualifiedName()
        : call.scopeTypeFqn();

// AFTER
for (JavaMethodNode.MethodCall call : method.getCalls()) {
    String targetClassFqn = "this".equals(call.targetClassFqn())
        ? cls.getFullyQualifiedName()
        : call.targetClassFqn();
```

The rest of the loop body is unchanged.

- [ ] **Step 5: Update the test assertion in `JavaParserServiceTest.java`**

Find `parseFile_methodCallSameClass_capturedAsUnresolvedCall`. Change the assertion:

```java
// BEFORE
assertThat(runMethod.getUnresolvedCalls())
    .anyMatch(c -> c.methodName().equals("validate") && "this".equals(c.scopeTypeFqn()));

// AFTER
assertThat(runMethod.getCalls())
    .anyMatch(c -> c.methodName().equals("validate") && "this".equals(c.targetClassFqn()));
```

Also rename the test method itself to `parseFile_methodCallSameClass_capturedAsCall`.

- [ ] **Step 6: Run existing tests — verify they compile and pass**

```bash
./gradlew test
```

Expected: all 8 existing tests in `JavaParserServiceTest` pass. If any fail, fix before continuing.

- [ ] **Step 7: Commit**

```bash
git add build.gradle \
  src/main/java/com/oshapovalov/openknowledgebase/model/JavaMethodNode.java \
  src/main/java/com/oshapovalov/openknowledgebase/service/JavaParserService.java \
  src/main/java/com/oshapovalov/openknowledgebase/service/JavaIndexingService.java \
  src/test/java/com/oshapovalov/openknowledgebase/service/JavaParserServiceTest.java
git commit -m "refactor: rename UnresolvedCall to MethodCall, add symbol-solver dep"
```

---

### Task 2: Change `parseFile` to accept an injected `JavaParser`

Switches `JavaParserService` from `StaticJavaParser` to a caller-supplied `JavaParser` instance. No behavior change yet — `JavaIndexingService` passes `new JavaParser()` as a temporary placeholder.

**Files:**
- Modify: `src/main/java/com/oshapovalov/openknowledgebase/service/JavaParserService.java`
- Modify: `src/main/java/com/oshapovalov/openknowledgebase/service/JavaIndexingService.java`
- Modify: `src/test/java/com/oshapovalov/openknowledgebase/service/JavaParserServiceTest.java`

**Interfaces:**
- Consumes: nothing new
- Produces: `parseFile(File file, JavaParser parser)` — exact signature used by Task 4 and Task 5

- [ ] **Step 1: Update `JavaParserService.java` imports and `parseFile` signature**

Replace the import block at the top of `JavaParserService.java`. Remove `StaticJavaParser`, add `JavaParser`, `ParseResult`, logger imports:

```java
package com.oshapovalov.openknowledgebase.service;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.ImportDeclaration;
import com.github.javaparser.ast.body.*;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.type.Type;
import com.oshapovalov.openknowledgebase.model.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import java.io.File;
import java.util.*;
import java.util.stream.Collectors;
```

Add the logger field just after the class declaration line (before `JAVA_LANG`):

```java
@Service
public class JavaParserService {

    private static final Logger log = LoggerFactory.getLogger(JavaParserService.class);

    private static final Set<String> JAVA_LANG = Set.of(
```

Change the `parseFile` method signature and body:

```java
    public List<JavaClassNode> parseFile(File file, JavaParser parser) throws Exception {
        ParseResult<CompilationUnit> result = parser.parse(file);
        CompilationUnit cu = result.getResult()
            .orElseThrow(() -> new IllegalArgumentException("Failed to parse " + file.getName()));
        String packageName = cu.getPackageDeclaration()
            .map(pd -> pd.getNameAsString()).orElse("");
        Map<String, String> importMap = buildImportMap(cu);
```

(Everything after this line in `parseFile` is unchanged.)

- [ ] **Step 2: Update `JavaIndexingService` — pass `new JavaParser()` temporarily**

In `JavaIndexingService.indexAsync`, find the line:
```java
List<JavaClassNode> parsed = javaParserService.parseFile(file);
```
Change it to:
```java
List<JavaClassNode> parsed = javaParserService.parseFile(file, new JavaParser());
```

Add the import at the top of `JavaIndexingService.java`:
```java
import com.github.javaparser.JavaParser;
```

- [ ] **Step 3: Update all `parseFile` call sites in the test**

In `JavaParserServiceTest.java`, add import:
```java
import com.github.javaparser.JavaParser;
```

Then find every occurrence of `service.parseFile(file)` (there are 8 of them) and change each one to:
```java
service.parseFile(file, new JavaParser())
```

- [ ] **Step 4: Run tests**

```bash
./gradlew test
```

Expected: all 8 tests pass. Fix any compile errors before continuing.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/com/oshapovalov/openknowledgebase/service/JavaParserService.java \
  src/main/java/com/oshapovalov/openknowledgebase/service/JavaIndexingService.java \
  src/test/java/com/oshapovalov/openknowledgebase/service/JavaParserServiceTest.java
git commit -m "refactor: inject JavaParser into parseFile, remove StaticJavaParser"
```

---

### Task 3: Add type-solver detection helpers to `JavaIndexingService`

Adds three package-private static methods: `detectSourceRoots`, `detectClassDirectories`, and `buildTypeSolver`. Tests the detection helpers directly.

**Files:**
- Modify: `src/main/java/com/oshapovalov/openknowledgebase/service/JavaIndexingService.java`
- Create: `src/test/java/com/oshapovalov/openknowledgebase/service/JavaIndexingServiceTest.java`

**Interfaces:**
- Produces:
  - `static List<Path> detectSourceRoots(String rootPath)` — returns all existing source root paths
  - `static List<Path> detectClassDirectories(String rootPath)` — returns all existing compiled class dirs
  - `static TypeSolver buildTypeSolver(List<Path> sourceRoots, List<Path> classDirs, ClassLoader parentLoader)` — builds `CombinedTypeSolver`

- [ ] **Step 1: Write failing tests for `detectSourceRoots` and `detectClassDirectories`**

Create a new test class `src/test/java/com/oshapovalov/openknowledgebase/service/JavaIndexingServiceTest.java`:

```java
package com.oshapovalov.openknowledgebase.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class JavaIndexingServiceTest {

    @Test
    void detectSourceRoots_standardGradleLayout_findsMainJavaAndRoot(@TempDir Path dir) throws Exception {
        Path srcMainJava = dir.resolve("src/main/java");
        Files.createDirectories(srcMainJava);

        List<Path> roots = JavaIndexingService.detectSourceRoots(dir.toString());

        assertThat(roots).contains(srcMainJava);
        assertThat(roots).contains(dir); // fallback root always included when it exists
    }

    @Test
    void detectSourceRoots_noSubDirs_returnsOnlyRoot(@TempDir Path dir) {
        List<Path> roots = JavaIndexingService.detectSourceRoots(dir.toString());

        assertThat(roots).containsExactly(dir);
    }

    @Test
    void detectClassDirectories_gradleOutput_findsClassDir(@TempDir Path dir) throws Exception {
        Path classDir = dir.resolve("build/classes/java/main");
        Files.createDirectories(classDir);

        List<Path> dirs = JavaIndexingService.detectClassDirectories(dir.toString());

        assertThat(dirs).containsExactly(classDir);
    }

    @Test
    void detectClassDirectories_mavenOutput_findsTargetClasses(@TempDir Path dir) throws Exception {
        Path classDir = dir.resolve("target/classes");
        Files.createDirectories(classDir);

        List<Path> dirs = JavaIndexingService.detectClassDirectories(dir.toString());

        assertThat(dirs).containsExactly(classDir);
    }

    @Test
    void detectClassDirectories_noOutput_returnsEmpty(@TempDir Path dir) {
        List<Path> dirs = JavaIndexingService.detectClassDirectories(dir.toString());

        assertThat(dirs).isEmpty();
    }
}
```

- [ ] **Step 2: Run tests to verify they fail**

```bash
./gradlew test --tests "*.JavaIndexingServiceTest"
```

Expected: compilation error (`detectSourceRoots` and `detectClassDirectories` do not exist yet).

- [ ] **Step 3: Add imports to `JavaIndexingService.java`**

At the top of `JavaIndexingService.java`, add these imports (keep existing ones):

```java
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.resolution.TypeSolver;
import com.github.javaparser.symbolsolver.JavaSymbolSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.ClassLoaderTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver;
import java.net.URL;
import java.net.URLClassLoader;
```

- [ ] **Step 4: Add the three detection/builder methods to `JavaIndexingService`**

Add these three methods at the bottom of `JavaIndexingService`, before the closing `}`:

```java
    static List<Path> detectSourceRoots(String rootPath) {
        Path root = Paths.get(rootPath);
        List<Path> candidates = List.of(
            root.resolve("src/main/java"),
            root.resolve("src/test/java"),
            root
        );
        return candidates.stream().filter(p -> java.nio.file.Files.isDirectory(p)).toList();
    }

    static List<Path> detectClassDirectories(String rootPath) {
        Path root = Paths.get(rootPath);
        List<Path> candidates = List.of(
            root.resolve("build/classes/java/main"),
            root.resolve("build/classes/java/test"),
            root.resolve("target/classes"),
            root.resolve("target/test-classes"),
            root.resolve("out/production/classes")
        );
        return candidates.stream().filter(p -> java.nio.file.Files.isDirectory(p)).toList();
    }

    static TypeSolver buildTypeSolver(List<Path> sourceRoots, List<Path> classDirs,
                                      ClassLoader parentLoader) {
        CombinedTypeSolver solver = new CombinedTypeSolver();
        solver.add(new ReflectionTypeSolver(false));
        for (Path sourceRoot : sourceRoots) {
            solver.add(new JavaParserTypeSolver(sourceRoot));
        }
        for (Path classDir : classDirs) {
            try {
                URL url = classDir.toUri().toURL();
                URLClassLoader loader = new URLClassLoader(new URL[]{url}, parentLoader);
                solver.add(new ClassLoaderTypeSolver(loader));
            } catch (Exception e) {
                log.warn("Could not add class directory {}: {}", classDir, e.getMessage());
            }
        }
        return solver;
    }
```

Note: `java.nio.file.Files` is used with its full name inside the lambdas to avoid shadowing the existing `import java.nio.file.*` wildcard (which is already imported). You can use `Files.isDirectory(p)` directly — the wildcard import covers it. Either form works; keep it consistent with the rest of the file.

- [ ] **Step 5: Run tests**

```bash
./gradlew test
```

Expected: all existing tests pass, plus all 5 new `JavaIndexingServiceTest` tests pass.

- [ ] **Step 6: Commit**

```bash
git add src/main/java/com/oshapovalov/openknowledgebase/service/JavaIndexingService.java \
  src/test/java/com/oshapovalov/openknowledgebase/service/JavaIndexingServiceTest.java
git commit -m "feat: add type-solver detection helpers to JavaIndexingService"
```

---

### Task 4: Symbol Solver resolution in `parseMethod()` + same-package test

The core behavioral change. `parseMethod()` now calls `call.resolve()` first; on failure it falls back to the existing heuristic and logs a warning.

**Files:**
- Modify: `src/main/java/com/oshapovalov/openknowledgebase/service/JavaParserService.java`
- Modify: `src/test/java/com/oshapovalov/openknowledgebase/service/JavaParserServiceTest.java`

**Interfaces:**
- Consumes: `JavaMethodNode.MethodCall` (Task 1), `parseFile(File, JavaParser)` (Task 2)
- Produces: correct `targetClassFqn` values in `MethodCall` entries when solver is configured

- [ ] **Step 1: Write the failing same-package resolution test**

Add this test to `JavaParserServiceTest.java`.

First add these imports:
```java
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.symbolsolver.JavaSymbolSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver;
```

Then add the test method:

```java
    @Test
    void parseFile_samePackageMethodCall_symbolSolverResolvesCorrectClassFqn(@TempDir Path dir)
            throws Exception {
        // JavaParserTypeSolver requires package-directory structure
        Path pkgDir = dir.resolve("com/example");
        Files.createDirectories(pkgDir);

        writeJava(pkgDir, "UserService.java", """
            package com.example;
            public class UserService {
                public void save(String name) {}
            }
            """);
        File callerFile = writeJava(pkgDir, "OrderService.java", """
            package com.example;
            public class OrderService {
                private UserService userService;
                public void process() {
                    userService.save("test");
                }
            }
            """);

        CombinedTypeSolver solver = new CombinedTypeSolver();
        solver.add(new ReflectionTypeSolver(false));
        solver.add(new JavaParserTypeSolver(dir)); // dir = source root (parent of com/example)
        ParserConfiguration config = new ParserConfiguration()
            .setSymbolResolver(new JavaSymbolSolver(solver));
        JavaParser parser = new JavaParser(config);

        JavaClassNode cls = service.parseFile(callerFile, parser).get(0);
        JavaMethodNode processMethod = cls.getMethods().stream()
            .filter(m -> m.getName().equals("process"))
            .findFirst().orElseThrow();

        assertThat(processMethod.getCalls())
            .anyMatch(c -> "save".equals(c.methodName())
                        && "com.example.UserService".equals(c.targetClassFqn()));
    }
```

Also add the `java.nio.file.Files` import if not already present (it's used for `Files.createDirectories`):
```java
import java.nio.file.Files;
```

- [ ] **Step 2: Run test to verify it fails**

```bash
./gradlew test --tests "*.JavaParserServiceTest.parseFile_samePackageMethodCall_symbolSolverResolvesCorrectClassFqn"
```

Expected: FAIL — the current heuristic returns `"com.example.userService"` (lowercase variable name) instead of `"com.example.UserService"`.

- [ ] **Step 3: Add Symbol Solver resolution imports to `JavaParserService.java`**

Add these two imports to `JavaParserService.java`:

```java
import com.github.javaparser.resolution.UnsolvedSymbolException;
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration;
```

- [ ] **Step 4: Replace the `MethodCallExpr` loop in `parseMethod()` with solver-first logic**

Find the `findAll(MethodCallExpr.class)` block in `parseMethod()` (the one you updated in Task 1). Replace it entirely:

```java
        decl.findAll(MethodCallExpr.class).forEach(call -> {
            try {
                ResolvedMethodDeclaration resolved = call.resolve();
                String targetClassFqn = resolved.declaringType().getQualifiedName();
                node.getCalls().add(new JavaMethodNode.MethodCall(targetClassFqn, call.getNameAsString()));
            } catch (UnsolvedSymbolException | UnsupportedOperationException e) {
                log.warn("Could not resolve call {}.{}(): {}",
                    call.getScope().map(Object::toString).orElse("this"),
                    call.getNameAsString(), e.getMessage());
                String scopeFqn = call.getScope()
                    .map(scope -> resolveType(scope.toString(), importMap, packageName))
                    .orElse("this");
                node.getCalls().add(new JavaMethodNode.MethodCall(scopeFqn, call.getNameAsString()));
            }
        });
```

- [ ] **Step 5: Run the new test to verify it passes**

```bash
./gradlew test --tests "*.JavaParserServiceTest.parseFile_samePackageMethodCall_symbolSolverResolvesCorrectClassFqn"
```

Expected: PASS — `targetClassFqn` is now `"com.example.UserService"`.

- [ ] **Step 6: Run all tests to verify no regressions**

```bash
./gradlew test
```

Expected: all tests pass. The existing same-class call test still passes because `this`-scope calls (`validate()` with no scope) take the fallback path and produce `"this"` as before (the solver returns the current class FQN, but `"this"` also leads to the same CALLS resolution in Phase 5 — either is correct). If the test fails because `targetClassFqn` is now the class FQN instead of `"this"`, update the assertion to also accept the class FQN:

```java
assertThat(processMethod.getCalls())
    .anyMatch(c -> "validate".equals(c.methodName())
                && ("this".equals(c.targetClassFqn())
                    || "com.example.Processor".equals(c.targetClassFqn())));
```

- [ ] **Step 7: Commit**

```bash
git add src/main/java/com/oshapovalov/openknowledgebase/service/JavaParserService.java \
  src/test/java/com/oshapovalov/openknowledgebase/service/JavaParserServiceTest.java
git commit -m "feat: resolve method calls via JavaParser Symbol Solver with heuristic fallback"
```

---

### Task 5: Wire solver into `indexAsync` + Phase 5 field name

Replaces the temporary `new JavaParser()` in `indexAsync` with the solver-backed parser built from detected source roots and class dirs. Also updates the Phase 5 loop to use the `MethodCall` accessor names (if not already done in Task 1).

**Files:**
- Modify: `src/main/java/com/oshapovalov/openknowledgebase/service/JavaIndexingService.java`

**Interfaces:**
- Consumes: `detectSourceRoots`, `detectClassDirectories`, `buildTypeSolver` (Task 3); `parseFile(File, JavaParser)` (Task 2)

- [ ] **Step 1: Update `indexAsync` to build the solver before the parse loop**

In `JavaIndexingService.indexAsync`, find the block:

```java
        Map<String, JavaClassNode> classIndex = new LinkedHashMap<>();
        for (File file : javaFiles) {
            try {
                List<JavaClassNode> parsed = javaParserService.parseFile(file, new JavaParser());
```

Replace it with:

```java
        List<Path> sourceRoots = detectSourceRoots(path);
        List<Path> classDirs   = detectClassDirectories(path);
        TypeSolver typeSolver  = buildTypeSolver(sourceRoots, classDirs, getClass().getClassLoader());
        ParserConfiguration parserConfig = new ParserConfiguration()
            .setSymbolResolver(new JavaSymbolSolver(typeSolver));
        JavaParser parser = new JavaParser(parserConfig);

        Map<String, JavaClassNode> classIndex = new LinkedHashMap<>();
        for (File file : javaFiles) {
            try {
                List<JavaClassNode> parsed = javaParserService.parseFile(file, parser);
```

- [ ] **Step 2: Verify Phase 5 already uses the correct accessor names**

Confirm that Phase 5 already reads `method.getCalls()` and `call.targetClassFqn()` (done in Task 1). If it still uses the old names, apply the Task 1 rename now.

- [ ] **Step 3: Run all tests**

```bash
./gradlew test
```

Expected: all tests pass.

- [ ] **Step 4: Commit**

```bash
git add src/main/java/com/oshapovalov/openknowledgebase/service/JavaIndexingService.java
git commit -m "feat: wire Symbol Solver into indexAsync with auto-detected source and class roots"
```

---

## Verification

After all tasks are complete, manually verify end-to-end:

1. Start Neo4j (via docker-compose) and the application.
2. Index a Java project that has two classes in the same package where one calls a method on the other.
3. Query Neo4j: `MATCH (a:JavaMethod)-[:CALLS]->(b:JavaMethod) RETURN a.id, b.id LIMIT 20`
4. Confirm that `CALLS` edges appear for same-package method calls that were missing before.
