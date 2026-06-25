# Enrichment: Documentation & Embeddings — Design Spec
Date: 2026-06-25
Status: Approved

## Overview

A two-phase enrichment pipeline that generates natural-language documentation and vector embeddings for all `JavaClass`, `JavaMethod`, and `JavaField` nodes in the Neo4j graph. Triggered via HTTP API (same pattern as Java indexing), runs async with task tracking, and is fully resumable — only nodes where `documentation IS NULL` are processed.

---

## Architecture

```
EnrichmentController          — POST /api/enrichment/run
EnrichmentService             — @Async two-phase pipeline
  EnrichmentContextBuilder    — graph traversal, assembles per-entity prompts
  LlmClient (interface)       — generateDocumentation(prompt) + generateEmbedding(text)
    OllamaLlmClient           — HTTP to Ollama API
    OpenAiLlmClient           — HTTP to OpenAI API
```

New components follow the same package layout as indexing. `TaskRegistry` and `TaskStatus` are shared. `LlmClient` is selected at startup via `enrichment.provider` — one `@ConditionalOnProperty` bean, no runtime switching.

---

## Two-Phase Pipeline

### Phase 1 — Classes

Query: all resolved `JavaClass` nodes where `documentation IS NULL` (`resolved = true`).

For each class, `EnrichmentContextBuilder` traverses:
- Superclass chain (`EXTENDS`)
- Implemented interfaces (`IMPLEMENTS`)
- Annotations (`ANNOTATED_WITH`)
- Field names + types (`HAS_FIELD`)
- Package (`IN_PACKAGE`)
- Full `sourceCode`

After generation: `SET c.documentation = $doc, c.embedding = $embedding`.

All classes processed concurrently via a bounded thread pool (size 2 by default).

### Phase 2 — Methods + Fields

Begins only after all Phase 1 work completes, even if Phase 1 processed zero classes (all already documented). Phase 2 always runs independently.

Query: all `JavaMethod` and `JavaField` nodes where `documentation IS NULL`.

**Method context traversal:**
- Declaring class `simpleName`, `kind`, and freshly generated `documentation` (from Phase 1)
- Method `signature`, `modifiers`, `sourceCode`, return type, parameters, thrown exceptions
- Method annotations (`ANNOTATED_WITH`)

**Field context traversal:**
- Declaring class `simpleName` and generated `documentation`
- Field `name`, `typeFqn`, `modifiers`
- Field annotations (`ANNOTATED_WITH`)

Methods and fields are processed concurrently in the same thread pool.

---

## Resumability

Tracked directly on Neo4j nodes — no separate state table. A node is unprocessed when `documentation IS NULL`.

Restarting the process skips already-enriched nodes. To force re-processing a specific entity, clear its `documentation` property manually in Neo4j Browser. No forced full-rerun mechanism is built in.

Stubs (`resolved = false`) are excluded from Phase 1 — they have no `sourceCode`.

---

## Storage

Two new properties added to each entity node:

| Node | New properties |
|---|---|
| `JavaClass` | `documentation: String`, `embedding: float[]` |
| `JavaMethod` | `documentation: String`, `embedding: float[]` |
| `JavaField` | `documentation: String`, `embedding: float[]` |

**Embedding input:** The generated `documentation` string (not raw source code) is passed to `generateEmbedding()`, so embeddings are over the human-readable description.

---

## LLM Provider

Selected statically via `application.properties`. No runtime switching.

```properties
enrichment.provider=ollama          # ollama | openai
enrichment.thread-pool-size=2

enrichment.ollama.base-url=http://localhost:11434
enrichment.ollama.documentation-model=llama3
enrichment.ollama.embedding-model=nomic-embed-text

enrichment.openai.api-key=${OPENAI_API_KEY}
enrichment.openai.documentation-model=gpt-4o-mini
enrichment.openai.embedding-model=text-embedding-3-small
```

```java
interface LlmClient {
    String generateDocumentation(String prompt);
    float[] generateEmbedding(String text);
}
```

`OllamaLlmClient` uses `POST /api/generate` and `POST /api/embeddings`.
`OpenAiLlmClient` uses `POST /v1/chat/completions` and `POST /v1/embeddings`.
Both use Spring's `RestClient` — no third-party LLM SDK.

---

## Graph Traversal Queries

**Class context (one query per class):**
```cypher
MATCH (c:JavaClass {fullyQualifiedName: $fqn})
OPTIONAL MATCH (c)-[:EXTENDS]->(sup:JavaClass)
OPTIONAL MATCH (c)-[:IMPLEMENTS]->(iface:JavaClass)
OPTIONAL MATCH (c)-[:ANNOTATED_WITH]->(ann:JavaClass)
OPTIONAL MATCH (c)-[:HAS_FIELD]->(f:JavaField)
OPTIONAL MATCH (c)-[:IN_PACKAGE]->(p:JavaPackage)
RETURN c,
       collect(distinct sup.simpleName) AS superclasses,
       collect(distinct iface.simpleName) AS interfaces,
       collect(distinct ann.simpleName) AS annotations,
       collect(distinct f.name + ': ' + f.typeFqn) AS fields,
       p.name AS package
```

**Method context (one query per method):**
```cypher
MATCH (c:JavaClass)-[:HAS_METHOD]->(m:JavaMethod {id: $id})
OPTIONAL MATCH (m)-[:ANNOTATED_WITH]->(ann:JavaClass)
RETURN m,
       c.documentation AS classDoc,
       c.simpleName AS className,
       c.kind AS classKind,
       collect(distinct ann.simpleName) AS annotations
```

**Field context (one query per field):**
```cypher
MATCH (c:JavaClass)-[:HAS_FIELD]->(f:JavaField {id: $id})
OPTIONAL MATCH (f)-[:ANNOTATED_WITH]->(ann:JavaClass)
RETURN f,
       c.documentation AS classDoc,
       c.simpleName AS className,
       collect(distinct ann.simpleName) AS annotations
```

---

## API

```
POST /api/enrichment/run
  Request:  (no body)
  Response: { "taskId": "uuid", "status": "PENDING" }
```

Existing task endpoints surface enrichment progress:
```
GET /api/tasks
GET /api/tasks/{id}
```

### TaskStatus additions

```java
// added to TaskStatus
private int classesFound;
private int classesProcessed;
private int methodsFound;
private int methodsProcessed;
private int fieldsFound;
private int fieldsProcessed;
```

Task type: `ENRICHMENT` — add this value to `TaskStatusEnum`. Per-entity errors use the entity's FQN as the "file" field in the existing `errors` list.

---

## Package Structure

```
controller/
  EnrichmentController
service/
  EnrichmentService           — @Async pipeline
  EnrichmentContextBuilder    — graph traversal + prompt assembly
  LlmClient                   — interface
  OllamaLlmClient             — @ConditionalOnProperty("ollama")
  OpenAiLlmClient             — @ConditionalOnProperty("openai")
model/
  (TaskStatus extended with enrichment progress fields)
```

---

## Dependencies

No new dependencies. Uses:
- `spring-boot-starter-data-neo4j` (already present) — graph queries
- `spring-boot-starter-webmvc` (already present) — `RestClient` for LLM HTTP calls

---

## Testing

- `EnrichmentContextBuilderTest` — mock Neo4j driver, verify prompt assembly for each entity type
- `OllamaLlmClientTest` / `OpenAiLlmClientTest` — mock HTTP server (`MockRestServiceServer`), verify request/response parsing
- `EnrichmentServiceTest` — mock `LlmClient` and Neo4j, verify phase ordering (Phase 2 does not start until Phase 1 completes), resumability (already-documented nodes skipped), error isolation (one failed entity doesn't abort the run)

---

## Out of Scope

- Choosing different models per entity type
- Re-run / force-refresh API endpoint
- Embedding similarity search endpoints (stored in Neo4j but not queried here)
- Prompt versioning or documentation quality scoring
