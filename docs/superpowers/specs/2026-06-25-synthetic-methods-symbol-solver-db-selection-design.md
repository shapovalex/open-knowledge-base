# Design Spec: Synthetic Methods, Symbol Solver Enhancements, Per-task DB Selection
Date: 2026-06-25

## Overview

Three independent improvements to the Java knowledge graph indexer:

1. **Synthetic methods** — Lombok-generated methods, annotation-processor methods (Spring Data, MapStruct), and runtime proxy metadata (Spring AOP) appear in the graph alongside parsed source methods.
2. **Symbol solver enhancements** — `JarTypeSolver` support for better CALLS resolution, plus two new relationship types: `INSTANTIATES` (from `new X()`) and method-reference `CALLS` (`Foo::bar`).
3. **Per-task database selection** — each indexing request can target a named Neo4j database within the same server instance; shown in the task table.

---

## Architecture

No new top-level packages. Changes slot into existing structure:

```
service/
  JavaParserService          — unchanged
  SyntheticMethodEnricher    — NEW: post-processes JavaClassNode after parsing
  JavaIndexingService        — MODIFIED: database param, JarTypeSolver, INSTANTIATES,
                               method-reference CALLS, calls SyntheticMethodEnricher
model/
  JavaMethodNode             — MODIFIED: synthetic, generatedBy, proxyBehaviors fields
  JavaFieldNode              — MODIFIED: lazyProxy field
  TaskStatus                 — MODIFIED: database field
controller/
  JavaIndexingController     — MODIFIED: IndexRequest adds optional database field
static/
  index.html                 — MODIFIED: database input field
  app.js                     — MODIFIED: database column in task table
```

No new Gradle dependencies — `javaparser-symbol-solver-core` is already declared.

---

## Feature 1: Synthetic Method Enrichment

### `SyntheticMethodEnricher` (new service)

Runs after `JavaParserService.parseFile()` returns, before Neo4j write. Operates on each `JavaClassNode` in two passes.

**Pass 1 — Generate synthetic method stubs**

Inspects class-level and field-level annotations. Appends `JavaMethodNode` stubs for each inferred generated method. Each stub has:
- `synthetic: true`
- `generatedBy: "<framework>:<annotation>"` (e.g. `"lombok:@Data"`, `"spring-data:CrudRepository"`, `"mapstruct:@Mapper"`)
- `modifiers`, `signature`, `id` computed by the same rules as real methods
- `sourceCode: ""`
- `declaringClassFqn` pointing to the owning class

**Lombok rules:**

| Annotation | Methods generated |
|---|---|
| `@Getter` on field or class | `getFieldName()` per non-static field; `isFieldName()` for `boolean` fields |
| `@Setter` on field or class | `setFieldName(FieldType)` per non-static, non-final field |
| `@ToString` / `@Data` | `toString()` |
| `@EqualsAndHashCode` / `@Data` | `equals(Object)`, `hashCode()`, `canEqual(Object)` |
| `@AllArgsConstructor` / `@Data` | constructor with all fields as parameters |
| `@NoArgsConstructor` | no-arg constructor |
| `@RequiredArgsConstructor` | constructor with `final` and `@NonNull` fields |
| `@Builder` | `builder()` static method on the class |
| `@Value` | getters + `equals`, `hashCode`, `canEqual`, `toString`, all-args constructor (no setters) |

`@Data` is treated as `@Getter + @Setter + @ToString + @EqualsAndHashCode + @RequiredArgsConstructor`.

**Spring Data rules:**

Classes or interfaces whose direct superinterface is `CrudRepository` or `JpaRepository` (detected via `interfaceFqns`) get stubs for: `save`, `saveAll`, `findById`, `existsById`, `findAll`, `findAllById`, `count`, `deleteById`, `delete`, `deleteAllById`, `deleteAll`.

**MapStruct rules:**

Interfaces annotated `@Mapper` have all their declared abstract methods marked `synthetic: true` and `generatedBy: "mapstruct:@Mapper"` in-place (they already exist as parsed nodes; the enricher sets the flags rather than adding new nodes).

---

**Pass 2 — Runtime proxy metadata**

Scans each existing `JavaMethodNode` for proxy annotations. Populates `proxyBehaviors: List<String>` on the node.

| Annotation on method | Value added to `proxyBehaviors` |
|---|---|
| `@Transactional` | `"TRANSACTIONAL"` |
| `@Cacheable` | `"CACHEABLE"` |
| `@CacheEvict` | `"CACHE_EVICT"` |
| `@CachePut` | `"CACHE_PUT"` |
| `@Async` | `"ASYNC"` |

Hibernate lazy proxy detection: fields whose declared type is a class annotated `@Entity` get `lazyProxy: true` on `JavaFieldNode`. This check requires the full class index to be built first (to resolve whether the field's declared type carries `@Entity`), so it runs as a second enrichment pass in `JavaIndexingService` after all files are parsed — not per-file alongside Pass 1.

---

### Model changes

**`JavaMethodNode`** — three new fields:
```java
private boolean synthetic = false;
private String generatedBy;            // null for real methods
private List<String> proxyBehaviors = new ArrayList<>();
```

**`JavaFieldNode`** — one new field:
```java
private boolean lazyProxy = false;
```

---

### Neo4j write changes

Synthetic methods are written via the existing `JavaMethod` MERGE query with two additional properties set:

```cypher
MERGE (n:JavaMethod {id: m.id})
SET n.name = m.name, n.signature = m.signature,
    n.modifiers = m.modifiers, n.sourceCode = m.sourceCode,
    n.synthetic = m.synthetic, n.generatedBy = m.generatedBy
```

`proxyBehaviors` written as an array property on existing method nodes:

```cypher
SET n.proxyBehaviors = m.proxyBehaviors
```

`lazyProxy` written as a boolean property on field nodes:

```cypher
SET n.lazyProxy = f.lazyProxy
```

No new relationship types for this feature. Synthetic methods link to their class via the existing `HAS_METHOD` relationship.

---

## Feature 2: Symbol Solver Enhancements

### 2a — JarTypeSolver

`buildTypeSolver` in `JavaIndexingService` gains a third discovery step after source roots and class dirs:

1. Scan `<projectRoot>/lib/`, `<projectRoot>/libs/`, `<projectRoot>/build/libs/` for `*.jar` files
2. Accept optional `classpathJars: List<String>` in `IndexRequest` — absolute paths to JARs or directories of JARs
3. Add a `JarTypeSolver` for each discovered JAR, all wrapped in a `CombinedTypeSolver` with `ExceptionHandlers.IGNORE_ALL`

The outer `CombinedTypeSolver` already uses `IGNORE_ALL` implicitly via the existing `ReflectionTypeSolver` fallback. Malformed or inaccessible JARs are silently skipped.

Effect: method calls to third-party library types that previously fell back to heuristic resolution now resolve to correct declaring class FQNs, producing higher-quality `CALLS` edges.

---

### 2b — `INSTANTIATES` relationship

In `JavaParserService.parseMethod()`, alongside `MethodCallExpr` collection, also collect `ObjectCreationExpr`:

```java
decl.findAll(ObjectCreationExpr.class).forEach(expr -> {
    try {
        ResolvedConstructorDeclaration resolved = expr.resolve();
        String targetFqn = resolved.declaringType().getQualifiedName();
        node.getInstantiates().add(targetFqn);
    } catch (UnsolvedSymbolException | UnsupportedOperationException | IllegalStateException e) {
        String heuristic = resolveType(expr.getType().getNameAsString(), importMap, packageName);
        if (heuristic != null) node.getInstantiates().add(heuristic);
    }
});
```

`JavaMethodNode` gains:
```java
private List<String> instantiates = new ArrayList<>();  // FQNs of instantiated types
```

Written to Neo4j as a new relationship:

```cypher
MATCH (m:JavaMethod {id: $methodId})
MATCH (t:JavaClass {fullyQualifiedName: $typeFqn})
MERGE (m)-[:INSTANTIATES]->(t)
```

---

### 2c — Method reference tracking

`MethodReferenceExpr` nodes (e.g. `Foo::bar`) collected in the same parse pass, appended to the existing `calls` list:

```java
decl.findAll(MethodReferenceExpr.class).forEach(ref -> {
    try {
        ResolvedMethodDeclaration resolved = ref.resolve();
        node.getCalls().add(new JavaMethodNode.MethodCall(
            resolved.declaringType().getQualifiedName(), resolved.getName()));
    } catch (UnsolvedSymbolException | UnsupportedOperationException | IllegalStateException e) {
        String scopeFqn = ref.getScope() instanceof TypeExpr te
            ? resolveType(te.getTypeAsString(), importMap, packageName)
            : null;
        node.getCalls().add(new JavaMethodNode.MethodCall(scopeFqn, ref.getIdentifier()));
    }
});
```

These produce `CALLS` edges via the existing Phase 5 write path — no new relationship type needed.

---

### Graph schema additions

| Relationship | From → To | Notes |
|---|---|---|
| `INSTANTIATES` | JavaMethod → JavaClass | from `new X()` expressions |

`CALLS` now also covers method references (`Foo::bar`).

---

## Feature 3: Per-task Database Selection

### API

`IndexRequest` gains an optional `database` field:

```java
public record IndexRequest(@NotBlank String path, List<String> classpathJars, String database) {}
```

`database` defaults to `"neo4j"` when null or blank. `classpathJars` is an optional JSON array of absolute paths to JARs or directories of JARs (for Feature 2 JarTypeSolver); defaults to empty list when absent.

### Backend threading

- `JavaIndexingController` passes `database` (defaulted) to `taskRegistry.createTask(type, path, database)` and `indexingService.indexAsync(taskId, path, classpathJars, database)`
- `TaskStatus` stores `database: String`
- `JavaIndexingService.writeToNeo4j(classIndex, database)` inserts `.in(database)` before `.run()` on every `neo4jClient.query(...)` call

### UI

**`index.html`** — second optional input beside the path:
```
[ /path/to/project ] [ Database (optional, default: neo4j) ] [ Index Java Sources ]
```

**`app.js`** — `database` field added to the `POST /api/indexing/java` body (omitted if blank). Task table gains a `Database` column from the `database` property on each task status object.

No Neo4j schema changes — `database` is driver-level routing only.

---

## Updated Graph Schema

### Node properties

| Label | New properties |
|---|---|
| `JavaMethod` | `synthetic` (boolean), `generatedBy` (string, nullable), `proxyBehaviors` (string[]) |
| `JavaField` | `lazyProxy` (boolean) |

### Relationships

| Relationship | From → To | Properties | Notes |
|---|---|---|---|
| `INSTANTIATES` | JavaMethod → JavaClass | — | new |
| `CALLS` | JavaMethod → JavaMethod | — | now covers method references |

All existing relationships unchanged.

---

## Out of Scope

- Builder inner-class method nodes (e.g. `MyClass.MyClassBuilder#name(String)`) — adding a nested class node for the builder is a separate concern
- Lombok `@SneakyThrows`, `@Synchronized`, `@Locked` — no new method signatures generated, only behaviour changes
- Hibernate `@OneToMany` / `@ManyToOne` proxy sub-classing — no source-visible method signatures to generate
- Switching between Neo4j server instances (different URIs/credentials)
- JAR auto-discovery from Gradle/Maven dependency caches
