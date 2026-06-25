# Enrichment: Documentation & Embeddings — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add a `POST /api/enrichment/run` endpoint that generates documentation and embeddings for all `JavaClass`, `JavaMethod`, and `JavaField` nodes in Neo4j via a resumable two-phase async pipeline backed by Ollama or OpenAI.

**Architecture:** Phase 1 enriches all unprocessed resolved classes (graph traversal + LLM doc + embedding). Phase 2 enriches methods and fields concurrently using freshly generated class documentation as context. Resumability is tracked directly on nodes (`documentation IS NULL` = unprocessed). The LLM provider is selected via `enrichment.provider` config property.

**Tech Stack:** Spring Boot 4.1, Java 25, Neo4j (via `Neo4jClient`), `RestClient` for HTTP, JUnit 5, Mockito, `MockRestServiceServer`

## Global Constraints

- Package prefix: `com.oshapovalov.openknowledgebase`
- Base source path: `src/main/java/com/oshapovalov/openknowledgebase`
- Base test path: `src/test/java/com/oshapovalov/openknowledgebase`
- No new library dependencies — use only what is already in `build.gradle`
- Follow existing code style: constructor injection, no field injection, `Logger` via `LoggerFactory.getLogger(...)`, Lombok `@Data` for config classes
- All Cypher uses `Neo4jClient` (not Neo4j repositories) — pass `.in(database)` on every query
- Thread-safe progress updates go through `TaskRegistry.mutate()` (already synchronized)
- Run all tests with: `./gradlew test`

---

## File Map

**Modified:**
- `src/main/java/.../model/TaskStatus.java` — add 6 enrichment progress fields to record
- `src/main/java/.../model/TaskStatusEnum.java` — add `ENRICHMENT` value
- `src/main/java/.../service/TaskRegistry.java` — add Holder fields, mutators, update `snapshot()`
- `src/main/java/.../AsyncConfig.java` — add `enrichmentExecutor` bean
- `src/main/resources/application.properties` — add enrichment config properties
- `src/test/java/.../controller/TasksControllerTest.java` — update `TaskStatus` constructor calls

**Created:**
- `src/main/java/.../config/EnrichmentProperties.java`
- `src/main/java/.../service/LlmClient.java`
- `src/main/java/.../service/OllamaLlmClient.java`
- `src/main/java/.../service/OpenAiLlmClient.java`
- `src/main/java/.../service/EnrichmentContextBuilder.java`
- `src/main/java/.../service/EnrichmentService.java`
- `src/main/java/.../controller/EnrichmentController.java`
- `src/test/java/.../service/OllamaLlmClientTest.java`
- `src/test/java/.../service/OpenAiLlmClientTest.java`
- `src/test/java/.../service/EnrichmentContextBuilderTest.java`
- `src/test/java/.../service/EnrichmentServiceTest.java`
- `src/test/java/.../controller/EnrichmentControllerTest.java`

---

## Task 1: Extend TaskStatus, TaskRegistry, and TaskStatusEnum

Adds enrichment progress fields to the shared task model, the registry holder, and the status enum. Updates the one test that constructs `TaskStatus` directly.

**Files:**
- Modify: `src/main/java/.../model/TaskStatus.java`
- Modify: `src/main/java/.../model/TaskStatusEnum.java`
- Modify: `src/main/java/.../service/TaskRegistry.java`
- Modify: `src/test/java/.../controller/TasksControllerTest.java`
- Modify: `src/test/java/.../service/TaskRegistryTest.java`

**Interfaces:**
- Produces: `TaskRegistry.setClassesFound(taskId, n)`, `incrementClassesProcessed(taskId)`, `setMethodsFound`, `incrementMethodsProcessed`, `setFieldsFound`, `incrementFieldsProcessed` — used by Task 6 (EnrichmentService)

- [ ] **Step 1: Write failing tests for new registry mutators**

```java
// In TaskRegistryTest — add these tests:

@Test
void setClassesFound_updatesCount() {
    String id = registry.createTask("ENRICHMENT", "/na");
    registry.setClassesFound(id, 7);
    assertThat(registry.getTask(id).get().classesFound()).isEqualTo(7);
}

@Test
void incrementClassesProcessed_incrementsEachCall() {
    String id = registry.createTask("ENRICHMENT", "/na");
    registry.incrementClassesProcessed(id);
    registry.incrementClassesProcessed(id);
    assertThat(registry.getTask(id).get().classesProcessed()).isEqualTo(2);
}

@Test
void setMethodsFound_updatesCount() {
    String id = registry.createTask("ENRICHMENT", "/na");
    registry.setMethodsFound(id, 3);
    assertThat(registry.getTask(id).get().methodsFound()).isEqualTo(3);
}

@Test
void incrementMethodsProcessed_incrementsEachCall() {
    String id = registry.createTask("ENRICHMENT", "/na");
    registry.incrementMethodsProcessed(id);
    assertThat(registry.getTask(id).get().methodsProcessed()).isEqualTo(1);
}

@Test
void setFieldsFound_updatesCount() {
    String id = registry.createTask("ENRICHMENT", "/na");
    registry.setFieldsFound(id, 5);
    assertThat(registry.getTask(id).get().fieldsFound()).isEqualTo(5);
}

@Test
void incrementFieldsProcessed_incrementsEachCall() {
    String id = registry.createTask("ENRICHMENT", "/na");
    registry.incrementFieldsProcessed(id);
    assertThat(registry.getTask(id).get().fieldsProcessed()).isEqualTo(1);
}
```

- [ ] **Step 2: Run tests — expect compilation failure**

```bash
./gradlew test --tests "*.TaskRegistryTest" 2>&1 | tail -20
```
Expected: compilation error — `classesFound()` does not exist on `TaskStatus`.

- [ ] **Step 3: Update TaskStatusEnum**

Replace the entire file:

```java
package com.oshapovalov.openknowledgebase.model;

public enum TaskStatusEnum {
    PENDING, RUNNING, COMPLETED, FAILED, ENRICHMENT
}
```

Wait — `ENRICHMENT` is the task *type*, not a status. The status values (PENDING/RUNNING/COMPLETED/FAILED) stay as-is. The type string `"ENRICHMENT"` is passed as a plain `String` to `createTask()`. **Do not add `ENRICHMENT` to `TaskStatusEnum`.** Leave `TaskStatusEnum.java` unchanged.

- [ ] **Step 4: Update TaskStatus record**

Replace the entire file:

```java
package com.oshapovalov.openknowledgebase.model;

import java.time.Instant;
import java.util.List;

public record TaskStatus(
    String taskId,
    String type,
    TaskStatusEnum status,
    String path,
    String database,
    Instant createdAt,
    Instant updatedAt,
    int filesFound,
    int filesProcessed,
    int classesFound,
    int classesProcessed,
    int methodsFound,
    int methodsProcessed,
    int fieldsFound,
    int fieldsProcessed,
    List<TaskError> errors
) {
    public record TaskError(String file, String message) {}
}
```

- [ ] **Step 5: Update TaskRegistry — Holder fields, mutators, snapshot**

Replace the entire file:

```java
package com.oshapovalov.openknowledgebase.service;

import com.oshapovalov.openknowledgebase.model.TaskStatus;
import com.oshapovalov.openknowledgebase.model.TaskStatus.TaskError;
import com.oshapovalov.openknowledgebase.model.TaskStatusEnum;
import org.springframework.stereotype.Component;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

@Component
public class TaskRegistry {
    private final Map<String, Holder> tasks = new ConcurrentHashMap<>();

    /** Backward-compatible overload — defaults database to "neo4j". */
    public String createTask(String type, String path) {
        return createTask(type, path, "neo4j");
    }

    public String createTask(String type, String path, String database) {
        String taskId = UUID.randomUUID().toString();
        tasks.put(taskId, new Holder(taskId, type, path, database));
        return taskId;
    }

    public void updateStatus(String taskId, TaskStatusEnum status) {
        mutate(taskId, h -> { h.status = status; });
    }

    public void setFilesFound(String taskId, int count) {
        mutate(taskId, h -> { h.filesFound = count; });
    }

    public void incrementFilesProcessed(String taskId) {
        mutate(taskId, h -> { h.filesProcessed++; });
    }

    public void setClassesFound(String taskId, int count) {
        mutate(taskId, h -> { h.classesFound = count; });
    }

    public void incrementClassesProcessed(String taskId) {
        mutate(taskId, h -> { h.classesProcessed++; });
    }

    public void setMethodsFound(String taskId, int count) {
        mutate(taskId, h -> { h.methodsFound = count; });
    }

    public void incrementMethodsProcessed(String taskId) {
        mutate(taskId, h -> { h.methodsProcessed++; });
    }

    public void setFieldsFound(String taskId, int count) {
        mutate(taskId, h -> { h.fieldsFound = count; });
    }

    public void incrementFieldsProcessed(String taskId) {
        mutate(taskId, h -> { h.fieldsProcessed++; });
    }

    public void addError(String taskId, String file, String message) {
        mutate(taskId, h -> h.errors.add(new TaskError(file, message)));
    }

    public Optional<TaskStatus> getTask(String taskId) {
        return Optional.ofNullable(tasks.get(taskId)).map(Holder::snapshot);
    }

    public List<TaskStatus> getAllTasks() {
        return tasks.values().stream().map(Holder::snapshot).toList();
    }

    private void mutate(String taskId, Consumer<Holder> action) {
        Holder h = tasks.get(taskId);
        if (h != null) {
            synchronized (h) {
                action.accept(h);
                h.updatedAt = Instant.now();
            }
        }
    }

    private static class Holder {
        final String taskId, type, path, database;
        final Instant createdAt = Instant.now();
        volatile Instant updatedAt = Instant.now();
        volatile TaskStatusEnum status = TaskStatusEnum.PENDING;
        volatile int filesFound, filesProcessed;
        volatile int classesFound, classesProcessed;
        volatile int methodsFound, methodsProcessed;
        volatile int fieldsFound, fieldsProcessed;
        final List<TaskError> errors = Collections.synchronizedList(new ArrayList<>());

        Holder(String taskId, String type, String path, String database) {
            this.taskId = taskId;
            this.type = type;
            this.path = path;
            this.database = database;
        }

        TaskStatus snapshot() {
            return new TaskStatus(taskId, type, status, path, database,
                createdAt, updatedAt, filesFound, filesProcessed,
                classesFound, classesProcessed, methodsFound, methodsProcessed,
                fieldsFound, fieldsProcessed, List.copyOf(errors));
        }
    }
}
```

- [ ] **Step 6: Fix TasksControllerTest — update TaskStatus constructor calls**

The test constructs `TaskStatus` directly. Add the 6 new zero-valued int fields before `List.of()`. Update both `new TaskStatus(...)` calls:

```java
// getTasks_returnsAllTasks — was:
new TaskStatus("id-1", "JAVA_INDEXING", TaskStatusEnum.COMPLETED, "/path",
    "neo4j", Instant.now(), Instant.now(), 10, 10, List.of())
// becomes:
new TaskStatus("id-1", "JAVA_INDEXING", TaskStatusEnum.COMPLETED, "/path",
    "neo4j", Instant.now(), Instant.now(), 10, 10, 0, 0, 0, 0, 0, 0, List.of())

// getTaskById_knownId_returnsTask — was:
new TaskStatus("id-1", "JAVA_INDEXING", TaskStatusEnum.RUNNING, "/path",
    "neo4j", Instant.now(), Instant.now(), 5, 2, List.of())
// becomes:
new TaskStatus("id-1", "JAVA_INDEXING", TaskStatusEnum.RUNNING, "/path",
    "neo4j", Instant.now(), Instant.now(), 5, 2, 0, 0, 0, 0, 0, 0, List.of())
```

- [ ] **Step 7: Run all tests — expect green**

```bash
./gradlew test 2>&1 | tail -20
```
Expected: BUILD SUCCESSFUL

- [ ] **Step 8: Commit**

```bash
git add src/main/java/com/oshapovalov/openknowledgebase/model/TaskStatus.java \
        src/main/java/com/oshapovalov/openknowledgebase/service/TaskRegistry.java \
        src/test/java/com/oshapovalov/openknowledgebase/service/TaskRegistryTest.java \
        src/test/java/com/oshapovalov/openknowledgebase/controller/TasksControllerTest.java
git commit -m "feat: add enrichment progress fields to TaskStatus and TaskRegistry"
```

---

## Task 2: EnrichmentProperties + enrichmentExecutor

Adds config binding for enrichment properties and a dedicated bounded thread pool for entity processing.

**Files:**
- Create: `src/main/java/.../config/EnrichmentProperties.java`
- Modify: `src/main/java/.../AsyncConfig.java`
- Modify: `src/main/resources/application.properties`

**Interfaces:**
- Produces: `EnrichmentProperties` bean — consumed by Tasks 3 and 6
- Produces: `enrichmentExecutor` bean (name `"enrichmentExecutor"`) — consumed by Task 6

- [ ] **Step 1: Create EnrichmentProperties**

```java
package com.oshapovalov.openknowledgebase.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "enrichment")
@Data
public class EnrichmentProperties {

    private String provider = "ollama";
    private int threadPoolSize = 2;
    private Ollama ollama = new Ollama();
    private Openai openai = new Openai();

    @Data
    public static class Ollama {
        private String baseUrl = "http://localhost:11434";
        private String documentationModel = "llama3";
        private String embeddingModel = "nomic-embed-text";
    }

    @Data
    public static class Openai {
        private String apiKey = "";
        private String documentationModel = "gpt-4o-mini";
        private String embeddingModel = "text-embedding-3-small";
    }
}
```

- [ ] **Step 2: Add enrichmentExecutor to AsyncConfig**

Add this bean to the existing `AsyncConfig` class (do not remove `taskExecutor`):

```java
@Bean(name = "enrichmentExecutor")
public Executor enrichmentExecutor(EnrichmentProperties props) {
    ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
    executor.setCorePoolSize(props.getThreadPoolSize());
    executor.setMaxPoolSize(props.getThreadPoolSize());
    executor.setQueueCapacity(500);
    executor.setThreadNamePrefix("enrichment-");
    executor.initialize();
    return executor;
}
```

Add the import: `import com.oshapovalov.openknowledgebase.config.EnrichmentProperties;`

- [ ] **Step 3: Add properties to application.properties**

Append to the existing file:

```properties
# Enrichment
enrichment.provider=ollama
enrichment.thread-pool-size=2
enrichment.ollama.base-url=http://localhost:11434
enrichment.ollama.documentation-model=llama3
enrichment.ollama.embedding-model=nomic-embed-text
enrichment.openai.api-key=${OPENAI_API_KEY:}
enrichment.openai.documentation-model=gpt-4o-mini
enrichment.openai.embedding-model=text-embedding-3-small
```

- [ ] **Step 4: Verify compilation**

```bash
./gradlew compileJava 2>&1 | tail -20
```
Expected: BUILD SUCCESSFUL

- [ ] **Step 5: Commit**

```bash
git add src/main/java/com/oshapovalov/openknowledgebase/config/EnrichmentProperties.java \
        src/main/java/com/oshapovalov/openknowledgebase/AsyncConfig.java \
        src/main/resources/application.properties
git commit -m "feat: add EnrichmentProperties config and enrichmentExecutor thread pool"
```

---

## Task 3: LlmClient interface + OllamaLlmClient

Defines the LLM abstraction and implements the Ollama HTTP client.

**Files:**
- Create: `src/main/java/.../service/LlmClient.java`
- Create: `src/main/java/.../service/OllamaLlmClient.java`
- Create: `src/test/java/.../service/OllamaLlmClientTest.java`

**Interfaces:**
- Produces: `LlmClient` interface with `generateDocumentation(String prompt): String` and `generateEmbedding(String text): float[]`
- Produces: `OllamaLlmClient implements LlmClient` — active when `enrichment.provider=ollama`

- [ ] **Step 1: Create LlmClient interface**

```java
package com.oshapovalov.openknowledgebase.service;

public interface LlmClient {
    String generateDocumentation(String prompt);
    float[] generateEmbedding(String text);
}
```

- [ ] **Step 2: Write failing tests for OllamaLlmClient**

```java
package com.oshapovalov.openknowledgebase.service;

import com.oshapovalov.openknowledgebase.config.EnrichmentProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class OllamaLlmClientTest {

    private MockRestServiceServer server;
    private OllamaLlmClient client;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        EnrichmentProperties props = new EnrichmentProperties();
        props.getOllama().setBaseUrl("http://localhost:11434");
        props.getOllama().setDocumentationModel("llama3");
        props.getOllama().setEmbeddingModel("nomic-embed-text");
        client = new OllamaLlmClient(builder, props);
    }

    @Test
    void generateDocumentation_returnsResponseField() {
        server.expect(requestTo("http://localhost:11434/api/generate"))
            .andExpect(method(org.springframework.http.HttpMethod.POST))
            .andRespond(withSuccess(
                "{\"response\":\"This class manages user accounts.\"}",
                MediaType.APPLICATION_JSON));

        String result = client.generateDocumentation("Document this class: ...");

        assertThat(result).isEqualTo("This class manages user accounts.");
        server.verify();
    }

    @Test
    void generateEmbedding_returnsFloatArray() {
        server.expect(requestTo("http://localhost:11434/api/embeddings"))
            .andExpect(method(org.springframework.http.HttpMethod.POST))
            .andRespond(withSuccess(
                "{\"embedding\":[0.1,0.2,0.3]}",
                MediaType.APPLICATION_JSON));

        float[] result = client.generateEmbedding("Some documentation text");

        assertThat(result).hasSize(3);
        assertThat(result[0]).isEqualTo(0.1f, org.assertj.core.data.Offset.offset(0.001f));
        assertThat(result[1]).isEqualTo(0.2f, org.assertj.core.data.Offset.offset(0.001f));
        assertThat(result[2]).isEqualTo(0.3f, org.assertj.core.data.Offset.offset(0.001f));
        server.verify();
    }
}
```

- [ ] **Step 3: Run tests — expect compilation failure**

```bash
./gradlew test --tests "*.OllamaLlmClientTest" 2>&1 | tail -10
```
Expected: compilation error — `OllamaLlmClient` does not exist.

- [ ] **Step 4: Implement OllamaLlmClient**

```java
package com.oshapovalov.openknowledgebase.service;

import com.oshapovalov.openknowledgebase.config.EnrichmentProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import java.util.List;
import java.util.Map;

@Component
@ConditionalOnProperty(name = "enrichment.provider", havingValue = "ollama", matchIfMissing = true)
public class OllamaLlmClient implements LlmClient {

    private final RestClient restClient;
    private final String documentationModel;
    private final String embeddingModel;

    public OllamaLlmClient(RestClient.Builder builder, EnrichmentProperties props) {
        EnrichmentProperties.Ollama cfg = props.getOllama();
        this.documentationModel = cfg.getDocumentationModel();
        this.embeddingModel = cfg.getEmbeddingModel();
        this.restClient = builder.baseUrl(cfg.getBaseUrl()).build();
    }

    @Override
    @SuppressWarnings("unchecked")
    public String generateDocumentation(String prompt) {
        Map<String, Object> response = restClient.post()
            .uri("/api/generate")
            .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
            .body(Map.of("model", documentationModel, "prompt", prompt, "stream", false))
            .retrieve()
            .body(Map.class);
        return (String) response.get("response");
    }

    @Override
    @SuppressWarnings("unchecked")
    public float[] generateEmbedding(String text) {
        Map<String, Object> response = restClient.post()
            .uri("/api/embeddings")
            .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
            .body(Map.of("model", embeddingModel, "prompt", text))
            .retrieve()
            .body(Map.class);
        List<Number> raw = (List<Number>) response.get("embedding");
        float[] result = new float[raw.size()];
        for (int i = 0; i < raw.size(); i++) result[i] = raw.get(i).floatValue();
        return result;
    }
}
```

- [ ] **Step 5: Run tests — expect green**

```bash
./gradlew test --tests "*.OllamaLlmClientTest" 2>&1 | tail -10
```
Expected: BUILD SUCCESSFUL, 2 tests passed.

- [ ] **Step 6: Commit**

```bash
git add src/main/java/com/oshapovalov/openknowledgebase/service/LlmClient.java \
        src/main/java/com/oshapovalov/openknowledgebase/service/OllamaLlmClient.java \
        src/test/java/com/oshapovalov/openknowledgebase/service/OllamaLlmClientTest.java
git commit -m "feat: add LlmClient interface and OllamaLlmClient implementation"
```

---

## Task 4: OpenAiLlmClient

Implements the OpenAI HTTP client for the same `LlmClient` interface.

**Files:**
- Create: `src/main/java/.../service/OpenAiLlmClient.java`
- Create: `src/test/java/.../service/OpenAiLlmClientTest.java`

**Interfaces:**
- Produces: `OpenAiLlmClient implements LlmClient` — active when `enrichment.provider=openai`

- [ ] **Step 1: Write failing tests for OpenAiLlmClient**

```java
package com.oshapovalov.openknowledgebase.service;

import com.oshapovalov.openknowledgebase.config.EnrichmentProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class OpenAiLlmClientTest {

    private MockRestServiceServer server;
    private OpenAiLlmClient client;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        EnrichmentProperties props = new EnrichmentProperties();
        props.getOpenai().setApiKey("test-key");
        props.getOpenai().setDocumentationModel("gpt-4o-mini");
        props.getOpenai().setEmbeddingModel("text-embedding-3-small");
        client = new OpenAiLlmClient(builder, props);
    }

    @Test
    void generateDocumentation_parsesChoicesContent() {
        server.expect(requestTo("https://api.openai.com/v1/chat/completions"))
            .andExpect(method(org.springframework.http.HttpMethod.POST))
            .andExpect(header("Authorization", "Bearer test-key"))
            .andRespond(withSuccess("""
                {"choices":[{"message":{"content":"Handles HTTP requests."}}]}
                """, MediaType.APPLICATION_JSON));

        String result = client.generateDocumentation("Document this: ...");

        assertThat(result).isEqualTo("Handles HTTP requests.");
        server.verify();
    }

    @Test
    void generateEmbedding_parsesDataEmbedding() {
        server.expect(requestTo("https://api.openai.com/v1/embeddings"))
            .andExpect(method(org.springframework.http.HttpMethod.POST))
            .andRespond(withSuccess("""
                {"data":[{"embedding":[0.5,0.6]}]}
                """, MediaType.APPLICATION_JSON));

        float[] result = client.generateEmbedding("Some text");

        assertThat(result).hasSize(2);
        assertThat(result[0]).isEqualTo(0.5f, org.assertj.core.data.Offset.offset(0.001f));
        server.verify();
    }
}
```

- [ ] **Step 2: Run tests — expect compilation failure**

```bash
./gradlew test --tests "*.OpenAiLlmClientTest" 2>&1 | tail -10
```
Expected: compilation error.

- [ ] **Step 3: Implement OpenAiLlmClient**

```java
package com.oshapovalov.openknowledgebase.service;

import com.oshapovalov.openknowledgebase.config.EnrichmentProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import java.util.List;
import java.util.Map;

@Component
@ConditionalOnProperty(name = "enrichment.provider", havingValue = "openai")
public class OpenAiLlmClient implements LlmClient {

    private final RestClient restClient;
    private final String documentationModel;
    private final String embeddingModel;

    public OpenAiLlmClient(RestClient.Builder builder, EnrichmentProperties props) {
        EnrichmentProperties.Openai cfg = props.getOpenai();
        this.documentationModel = cfg.getDocumentationModel();
        this.embeddingModel = cfg.getEmbeddingModel();
        this.restClient = builder
            .baseUrl("https://api.openai.com")
            .defaultHeader("Authorization", "Bearer " + cfg.getApiKey())
            .build();
    }

    @Override
    @SuppressWarnings("unchecked")
    public String generateDocumentation(String prompt) {
        Map<String, Object> response = restClient.post()
            .uri("/v1/chat/completions")
            .contentType(MediaType.APPLICATION_JSON)
            .body(Map.of(
                "model", documentationModel,
                "messages", List.of(Map.of("role", "user", "content", prompt))
            ))
            .retrieve()
            .body(Map.class);
        List<Map<String, Object>> choices = (List<Map<String, Object>>) response.get("choices");
        Map<String, Object> message = (Map<String, Object>) choices.get(0).get("message");
        return (String) message.get("content");
    }

    @Override
    @SuppressWarnings("unchecked")
    public float[] generateEmbedding(String text) {
        Map<String, Object> response = restClient.post()
            .uri("/v1/embeddings")
            .contentType(MediaType.APPLICATION_JSON)
            .body(Map.of("model", embeddingModel, "input", text))
            .retrieve()
            .body(Map.class);
        List<Map<String, Object>> data = (List<Map<String, Object>>) response.get("data");
        List<Number> raw = (List<Number>) data.get(0).get("embedding");
        float[] result = new float[raw.size()];
        for (int i = 0; i < raw.size(); i++) result[i] = raw.get(i).floatValue();
        return result;
    }
}
```

- [ ] **Step 4: Run tests — expect green**

```bash
./gradlew test --tests "*.OpenAiLlmClientTest" 2>&1 | tail -10
```
Expected: BUILD SUCCESSFUL, 2 tests passed.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/com/oshapovalov/openknowledgebase/service/OpenAiLlmClient.java \
        src/test/java/com/oshapovalov/openknowledgebase/service/OpenAiLlmClientTest.java
git commit -m "feat: add OpenAiLlmClient implementation"
```

---

## Task 5: EnrichmentContextBuilder

Graph traversal, context POJOs, prompt assembly, and Neo4j save methods. The context POJOs make prompt-building testable without any Neo4j mocking.

**Files:**
- Create: `src/main/java/.../service/EnrichmentContextBuilder.java`
- Create: `src/test/java/.../service/EnrichmentContextBuilderTest.java`

**Interfaces:**
- Produces:
  - `fetchUnprocessedClassFqns(database): List<String>`
  - `fetchClassContext(fqn, database): ClassEnrichmentContext`
  - `buildClassPrompt(ClassEnrichmentContext): String`
  - `saveClassEnrichment(fqn, doc, embedding, database): void`
  - `fetchUnprocessedMethodIds(database): List<String>`
  - `fetchMethodContext(id, database): MethodEnrichmentContext`
  - `buildMethodPrompt(MethodEnrichmentContext): String`
  - `saveMethodEnrichment(id, doc, embedding, database): void`
  - `fetchUnprocessedFieldIds(database): List<String>`
  - `fetchFieldContext(id, database): FieldEnrichmentContext`
  - `buildFieldPrompt(FieldEnrichmentContext): String`
  - `saveFieldEnrichment(id, doc, embedding, database): void`
  - Inner records: `ClassEnrichmentContext`, `MethodEnrichmentContext`, `FieldEnrichmentContext`

- [ ] **Step 1: Write failing tests for prompt builders (no Neo4j needed)**

```java
package com.oshapovalov.openknowledgebase.service;

import com.oshapovalov.openknowledgebase.service.EnrichmentContextBuilder.ClassEnrichmentContext;
import com.oshapovalov.openknowledgebase.service.EnrichmentContextBuilder.FieldEnrichmentContext;
import com.oshapovalov.openknowledgebase.service.EnrichmentContextBuilder.MethodEnrichmentContext;
import org.junit.jupiter.api.Test;
import org.springframework.data.neo4j.core.Neo4jClient;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class EnrichmentContextBuilderTest {

    private final EnrichmentContextBuilder builder =
        new EnrichmentContextBuilder(mock(Neo4jClient.class));

    @Test
    void buildClassPrompt_containsSimpleNameAndSourceCode() {
        ClassEnrichmentContext ctx = new ClassEnrichmentContext(
            "com.example.UserService", "UserService", "CLASS",
            "com.example", "public class UserService { }",
            List.of("BaseService"), List.of("UserRepo"), List.of("Service"),
            List.of("id: Long", "name: String")
        );

        String prompt = builder.buildClassPrompt(ctx);

        assertThat(prompt).contains("UserService");
        assertThat(prompt).contains("CLASS");
        assertThat(prompt).contains("com.example");
        assertThat(prompt).contains("BaseService");
        assertThat(prompt).contains("UserRepo");
        assertThat(prompt).contains("Service");
        assertThat(prompt).contains("public class UserService { }");
    }

    @Test
    void buildMethodPrompt_containsClassDocAndSignature() {
        MethodEnrichmentContext ctx = new MethodEnrichmentContext(
            "com.example.UserService#findById(Long)",
            "findById(Long id)",
            "public",
            "public User findById(Long id) { return repo.find(id); }",
            "com.example.User",
            "UserService",
            "CLASS",
            "Manages user accounts and persistence.",
            List.of("Transactional")
        );

        String prompt = builder.buildMethodPrompt(ctx);

        assertThat(prompt).contains("findById(Long id)");
        assertThat(prompt).contains("UserService");
        assertThat(prompt).contains("Manages user accounts and persistence.");
        assertThat(prompt).contains("Transactional");
        assertThat(prompt).contains("public User findById(Long id)");
    }

    @Test
    void buildFieldPrompt_containsClassDocAndFieldDetails() {
        FieldEnrichmentContext ctx = new FieldEnrichmentContext(
            "com.example.UserService#userRepository",
            "userRepository",
            "com.example.UserRepository",
            "private final",
            "UserService",
            "Manages user accounts and persistence.",
            List.of("Autowired")
        );

        String prompt = builder.buildFieldPrompt(ctx);

        assertThat(prompt).contains("userRepository");
        assertThat(prompt).contains("com.example.UserRepository");
        assertThat(prompt).contains("UserService");
        assertThat(prompt).contains("Manages user accounts and persistence.");
        assertThat(prompt).contains("Autowired");
    }
}
```

- [ ] **Step 2: Run tests — expect compilation failure**

```bash
./gradlew test --tests "*.EnrichmentContextBuilderTest" 2>&1 | tail -10
```
Expected: compilation error — `EnrichmentContextBuilder` does not exist.

- [ ] **Step 3: Implement EnrichmentContextBuilder**

```java
package com.oshapovalov.openknowledgebase.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.stereotype.Component;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Component
public class EnrichmentContextBuilder {

    private static final Logger log = LoggerFactory.getLogger(EnrichmentContextBuilder.class);

    private final Neo4jClient neo4jClient;

    public EnrichmentContextBuilder(Neo4jClient neo4jClient) {
        this.neo4jClient = neo4jClient;
    }

    // ── Context POJOs ──────────────────────────────────────────────────────────

    public record ClassEnrichmentContext(
        String fqn, String simpleName, String kind, String packageName,
        String sourceCode, List<String> superclasses, List<String> interfaces,
        List<String> annotations, List<String> fields
    ) {}

    public record MethodEnrichmentContext(
        String id, String signature, String modifiers, String sourceCode,
        String returnTypeFqn, String className, String classKind, String classDoc,
        List<String> annotations
    ) {}

    public record FieldEnrichmentContext(
        String id, String name, String typeFqn, String modifiers,
        String className, String classDoc, List<String> annotations
    ) {}

    // ── Fetch unprocessed IDs ──────────────────────────────────────────────────

    public List<String> fetchUnprocessedClassFqns(String database) {
        Collection<Map<String, Object>> rows = neo4jClient
            .query("MATCH (c:JavaClass) WHERE c.resolved = true AND c.documentation IS NULL " +
                   "RETURN c.fullyQualifiedName AS fqn")
            .in(database).fetch().all();
        return rows.stream().map(r -> (String) r.get("fqn")).toList();
    }

    public List<String> fetchUnprocessedMethodIds(String database) {
        Collection<Map<String, Object>> rows = neo4jClient
            .query("MATCH (m:JavaMethod) WHERE m.documentation IS NULL RETURN m.id AS id")
            .in(database).fetch().all();
        return rows.stream().map(r -> (String) r.get("id")).toList();
    }

    public List<String> fetchUnprocessedFieldIds(String database) {
        Collection<Map<String, Object>> rows = neo4jClient
            .query("MATCH (f:JavaField) WHERE f.documentation IS NULL RETURN f.id AS id")
            .in(database).fetch().all();
        return rows.stream().map(r -> (String) r.get("id")).toList();
    }

    // ── Fetch context ──────────────────────────────────────────────────────────

    public ClassEnrichmentContext fetchClassContext(String fqn, String database) {
        Optional<Map<String, Object>> row = neo4jClient.query("""
            MATCH (c:JavaClass {fullyQualifiedName: $fqn})
            OPTIONAL MATCH (c)-[:EXTENDS]->(sup:JavaClass)
            OPTIONAL MATCH (c)-[:IMPLEMENTS]->(iface:JavaClass)
            OPTIONAL MATCH (c)-[:ANNOTATED_WITH]->(ann:JavaClass)
            OPTIONAL MATCH (c)-[:HAS_FIELD]->(f:JavaField)
            OPTIONAL MATCH (c)-[:IN_PACKAGE]->(p:JavaPackage)
            RETURN c.simpleName AS simpleName, c.kind AS kind,
                   c.sourceCode AS sourceCode,
                   collect(DISTINCT sup.simpleName) AS superclasses,
                   collect(DISTINCT iface.simpleName) AS interfaces,
                   collect(DISTINCT ann.simpleName) AS annotations,
                   collect(DISTINCT (f.name + ': ' + f.typeFqn)) AS fields,
                   p.name AS package
            """)
            .in(database).bindAll(Map.of("fqn", fqn)).fetch().first();
        if (row.isEmpty()) {
            log.warn("No context found for class {}", fqn);
            return new ClassEnrichmentContext(fqn, fqn, "CLASS", "", "", List.of(), List.of(), List.of(), List.of());
        }
        Map<String, Object> r = row.get();
        return new ClassEnrichmentContext(
            fqn,
            str(r, "simpleName"),
            str(r, "kind"),
            str(r, "package"),
            str(r, "sourceCode"),
            strings(r, "superclasses"),
            strings(r, "interfaces"),
            strings(r, "annotations"),
            strings(r, "fields")
        );
    }

    public MethodEnrichmentContext fetchMethodContext(String id, String database) {
        Optional<Map<String, Object>> row = neo4jClient.query("""
            MATCH (c:JavaClass)-[:HAS_METHOD]->(m:JavaMethod {id: $id})
            OPTIONAL MATCH (m)-[:ANNOTATED_WITH]->(ann:JavaClass)
            RETURN m.signature AS signature, m.modifiers AS modifiers,
                   m.sourceCode AS sourceCode, m.returnTypeFqn AS returnTypeFqn,
                   c.documentation AS classDoc, c.simpleName AS className,
                   c.kind AS classKind,
                   collect(DISTINCT ann.simpleName) AS annotations
            """)
            .in(database).bindAll(Map.of("id", id)).fetch().first();
        if (row.isEmpty()) {
            log.warn("No context found for method {}", id);
            return new MethodEnrichmentContext(id, id, "", "", "", "", "CLASS", "", List.of());
        }
        Map<String, Object> r = row.get();
        return new MethodEnrichmentContext(
            id,
            str(r, "signature"),
            str(r, "modifiers"),
            str(r, "sourceCode"),
            str(r, "returnTypeFqn"),
            str(r, "className"),
            str(r, "classKind"),
            str(r, "classDoc"),
            strings(r, "annotations")
        );
    }

    public FieldEnrichmentContext fetchFieldContext(String id, String database) {
        Optional<Map<String, Object>> row = neo4jClient.query("""
            MATCH (c:JavaClass)-[:HAS_FIELD]->(f:JavaField {id: $id})
            OPTIONAL MATCH (f)-[:ANNOTATED_WITH]->(ann:JavaClass)
            RETURN f.name AS name, f.typeFqn AS typeFqn, f.modifiers AS modifiers,
                   c.documentation AS classDoc, c.simpleName AS className,
                   collect(DISTINCT ann.simpleName) AS annotations
            """)
            .in(database).bindAll(Map.of("id", id)).fetch().first();
        if (row.isEmpty()) {
            log.warn("No context found for field {}", id);
            return new FieldEnrichmentContext(id, id, "", "", "", "", List.of());
        }
        Map<String, Object> r = row.get();
        return new FieldEnrichmentContext(
            id,
            str(r, "name"),
            str(r, "typeFqn"),
            str(r, "modifiers"),
            str(r, "className"),
            str(r, "classDoc"),
            strings(r, "annotations")
        );
    }

    // ── Prompt builders ────────────────────────────────────────────────────────

    public String buildClassPrompt(ClassEnrichmentContext ctx) {
        StringBuilder sb = new StringBuilder();
        sb.append("Generate concise technical documentation for the following Java ")
          .append(ctx.kind()).append(".\n")
          .append("Describe its purpose, key responsibilities, and notable design decisions.\n")
          .append("Respond with plain text only — no markdown headers.\n\n")
          .append("Name: ").append(ctx.simpleName()).append(" (").append(ctx.kind()).append(")\n")
          .append("Package: ").append(ctx.packageName()).append("\n");
        if (!ctx.superclasses().isEmpty())
            sb.append("Extends: ").append(String.join(", ", ctx.superclasses())).append("\n");
        if (!ctx.interfaces().isEmpty())
            sb.append("Implements: ").append(String.join(", ", ctx.interfaces())).append("\n");
        if (!ctx.annotations().isEmpty())
            sb.append("Annotations: ").append(String.join(", ", ctx.annotations())).append("\n");
        if (!ctx.fields().isEmpty())
            sb.append("Fields: ").append(String.join("; ", ctx.fields())).append("\n");
        sb.append("\nSource code:\n").append(ctx.sourceCode());
        return sb.toString();
    }

    public String buildMethodPrompt(MethodEnrichmentContext ctx) {
        StringBuilder sb = new StringBuilder();
        sb.append("Generate concise technical documentation for the following Java method.\n")
          .append("Describe its purpose, parameters, return value, and notable behavior.\n")
          .append("Respond with plain text only — no markdown headers.\n\n")
          .append("Class: ").append(ctx.className()).append(" (").append(ctx.classKind()).append(")\n");
        if (ctx.classDoc() != null && !ctx.classDoc().isBlank())
            sb.append("Class documentation: ").append(ctx.classDoc()).append("\n");
        sb.append("Method: ").append(ctx.signature()).append("\n")
          .append("Modifiers: ").append(ctx.modifiers()).append("\n");
        if (!ctx.annotations().isEmpty())
            sb.append("Annotations: ").append(String.join(", ", ctx.annotations())).append("\n");
        sb.append("\nSource code:\n").append(ctx.sourceCode());
        return sb.toString();
    }

    public String buildFieldPrompt(FieldEnrichmentContext ctx) {
        StringBuilder sb = new StringBuilder();
        sb.append("Generate concise technical documentation for the following Java field.\n")
          .append("Describe its purpose and usage within the class.\n")
          .append("Respond with plain text only — no markdown headers.\n\n")
          .append("Class: ").append(ctx.className()).append("\n");
        if (ctx.classDoc() != null && !ctx.classDoc().isBlank())
            sb.append("Class documentation: ").append(ctx.classDoc()).append("\n");
        sb.append("Field: ").append(ctx.name()).append(": ").append(ctx.typeFqn()).append("\n")
          .append("Modifiers: ").append(ctx.modifiers()).append("\n");
        if (!ctx.annotations().isEmpty())
            sb.append("Annotations: ").append(String.join(", ", ctx.annotations())).append("\n");
        return sb.toString();
    }

    // ── Save enrichment ────────────────────────────────────────────────────────

    public void saveClassEnrichment(String fqn, String doc, float[] embedding, String database) {
        neo4jClient.query(
            "MATCH (c:JavaClass {fullyQualifiedName: $fqn}) SET c.documentation = $doc, c.embedding = $embedding")
            .in(database)
            .bindAll(Map.of("fqn", fqn, "doc", doc, "embedding", toDoubleList(embedding)))
            .run();
    }

    public void saveMethodEnrichment(String id, String doc, float[] embedding, String database) {
        neo4jClient.query(
            "MATCH (m:JavaMethod {id: $id}) SET m.documentation = $doc, m.embedding = $embedding")
            .in(database)
            .bindAll(Map.of("id", id, "doc", doc, "embedding", toDoubleList(embedding)))
            .run();
    }

    public void saveFieldEnrichment(String id, String doc, float[] embedding, String database) {
        neo4jClient.query(
            "MATCH (f:JavaField {id: $id}) SET f.documentation = $doc, f.embedding = $embedding")
            .in(database)
            .bindAll(Map.of("id", id, "doc", doc, "embedding", toDoubleList(embedding)))
            .run();
    }

    // ── Helpers ────────────────────────────────────────────────────────────────

    private static String str(Map<String, Object> row, String key) {
        Object val = row.get(key);
        return val == null ? "" : val.toString();
    }

    @SuppressWarnings("unchecked")
    private static List<String> strings(Map<String, Object> row, String key) {
        Object val = row.get(key);
        if (val instanceof List<?> list) return list.stream().map(Object::toString).toList();
        return List.of();
    }

    private static List<Double> toDoubleList(float[] arr) {
        double[] d = new double[arr.length];
        for (int i = 0; i < arr.length; i++) d[i] = arr[i];
        return java.util.Arrays.stream(d).boxed().toList();
    }
}
```

**Note on embedding storage:** Neo4j stores float arrays as `List<Double>` when passed via `Neo4jClient`. The `toDoubleList` helper converts `float[]` to `List<Double>` for Cypher parameter binding.

- [ ] **Step 4: Run tests — expect green**

```bash
./gradlew test --tests "*.EnrichmentContextBuilderTest" 2>&1 | tail -10
```
Expected: BUILD SUCCESSFUL, 3 tests passed.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/com/oshapovalov/openknowledgebase/service/EnrichmentContextBuilder.java \
        src/test/java/com/oshapovalov/openknowledgebase/service/EnrichmentContextBuilderTest.java
git commit -m "feat: add EnrichmentContextBuilder with graph traversal and prompt assembly"
```

---

## Task 6: EnrichmentService

Two-phase async pipeline. Phase 1 enriches classes; Phase 2 (always runs) enriches methods and fields concurrently. Uses the bounded `enrichmentExecutor` for per-entity LLM calls.

**Files:**
- Create: `src/main/java/.../service/EnrichmentService.java`
- Create: `src/test/java/.../service/EnrichmentServiceTest.java`

**Interfaces:**
- Consumes: `TaskRegistry` mutators from Task 1, `EnrichmentContextBuilder` from Task 5, `LlmClient` from Task 3/4, `enrichmentExecutor` bean from Task 2
- Produces: `enrichAsync(taskId: String, database: String): void` — called by Task 7 (controller)

- [ ] **Step 1: Write failing tests for EnrichmentService**

```java
package com.oshapovalov.openknowledgebase.service;

import com.oshapovalov.openknowledgebase.model.TaskStatusEnum;
import com.oshapovalov.openknowledgebase.service.EnrichmentContextBuilder.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.concurrent.Executor;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class EnrichmentServiceTest {

    // Synchronous executor so CompletableFuture.runAsync runs inline
    private final Executor syncExecutor = Runnable::run;

    private TaskRegistry taskRegistry;
    private EnrichmentContextBuilder contextBuilder;
    private LlmClient llmClient;
    private EnrichmentService service;

    @BeforeEach
    void setUp() {
        taskRegistry = mock(TaskRegistry.class);
        contextBuilder = mock(EnrichmentContextBuilder.class);
        llmClient = mock(LlmClient.class);
        service = new EnrichmentService(taskRegistry, contextBuilder, llmClient, syncExecutor);
    }

    @Test
    void enrichAsync_setsRunningThenCompleted() {
        when(contextBuilder.fetchUnprocessedClassFqns("neo4j")).thenReturn(List.of());
        when(contextBuilder.fetchUnprocessedMethodIds("neo4j")).thenReturn(List.of());
        when(contextBuilder.fetchUnprocessedFieldIds("neo4j")).thenReturn(List.of());

        service.enrichAsync("task-1", "neo4j");

        verify(taskRegistry).updateStatus("task-1", TaskStatusEnum.RUNNING);
        verify(taskRegistry).updateStatus("task-1", TaskStatusEnum.COMPLETED);
    }

    @Test
    void enrichAsync_phase1EnrichesClass_phase2AlwaysRuns() {
        String fqn = "com.example.Foo";
        ClassEnrichmentContext classCtx = new ClassEnrichmentContext(
            fqn, "Foo", "CLASS", "com.example", "public class Foo {}",
            List.of(), List.of(), List.of(), List.of());

        when(contextBuilder.fetchUnprocessedClassFqns("neo4j")).thenReturn(List.of(fqn));
        when(contextBuilder.fetchClassContext(fqn, "neo4j")).thenReturn(classCtx);
        when(llmClient.generateDocumentation(any())).thenReturn("Foo does things.");
        when(llmClient.generateEmbedding(any())).thenReturn(new float[]{0.1f});
        when(contextBuilder.fetchUnprocessedMethodIds("neo4j")).thenReturn(List.of());
        when(contextBuilder.fetchUnprocessedFieldIds("neo4j")).thenReturn(List.of());

        service.enrichAsync("task-1", "neo4j");

        verify(contextBuilder).saveClassEnrichment(eq(fqn), eq("Foo does things."), any(), eq("neo4j"));
        verify(taskRegistry).incrementClassesProcessed("task-1");
        // Phase 2 fetches always happen
        verify(contextBuilder).fetchUnprocessedMethodIds("neo4j");
        verify(contextBuilder).fetchUnprocessedFieldIds("neo4j");
    }

    @Test
    void enrichAsync_classError_recordsErrorAndContinuesToPhase2() {
        when(contextBuilder.fetchUnprocessedClassFqns("neo4j")).thenReturn(List.of("com.example.Bad"));
        when(contextBuilder.fetchClassContext("com.example.Bad", "neo4j"))
            .thenThrow(new RuntimeException("LLM timeout"));
        when(contextBuilder.fetchUnprocessedMethodIds("neo4j")).thenReturn(List.of());
        when(contextBuilder.fetchUnprocessedFieldIds("neo4j")).thenReturn(List.of());

        service.enrichAsync("task-1", "neo4j");

        verify(taskRegistry).addError(eq("task-1"), eq("com.example.Bad"), contains("LLM timeout"));
        verify(taskRegistry).updateStatus("task-1", TaskStatusEnum.COMPLETED);
        // Phase 2 still runs
        verify(contextBuilder).fetchUnprocessedMethodIds("neo4j");
    }

    @Test
    void enrichAsync_methodAndFieldEnriched() {
        String methodId = "com.example.Foo#bar()";
        String fieldId = "com.example.Foo#name";
        MethodEnrichmentContext methodCtx = new MethodEnrichmentContext(
            methodId, "bar()", "public", "public void bar() {}", "void",
            "Foo", "CLASS", "Foo does things.", List.of());
        FieldEnrichmentContext fieldCtx = new FieldEnrichmentContext(
            fieldId, "name", "String", "private", "Foo", "Foo does things.", List.of());

        when(contextBuilder.fetchUnprocessedClassFqns("neo4j")).thenReturn(List.of());
        when(contextBuilder.fetchUnprocessedMethodIds("neo4j")).thenReturn(List.of(methodId));
        when(contextBuilder.fetchUnprocessedFieldIds("neo4j")).thenReturn(List.of(fieldId));
        when(contextBuilder.fetchMethodContext(methodId, "neo4j")).thenReturn(methodCtx);
        when(contextBuilder.fetchFieldContext(fieldId, "neo4j")).thenReturn(fieldCtx);
        when(llmClient.generateDocumentation(any())).thenReturn("Some doc.");
        when(llmClient.generateEmbedding(any())).thenReturn(new float[]{0.5f});

        service.enrichAsync("task-2", "neo4j");

        verify(contextBuilder).saveMethodEnrichment(eq(methodId), eq("Some doc."), any(), eq("neo4j"));
        verify(contextBuilder).saveFieldEnrichment(eq(fieldId), eq("Some doc."), any(), eq("neo4j"));
        verify(taskRegistry).incrementMethodsProcessed("task-2");
        verify(taskRegistry).incrementFieldsProcessed("task-2");
    }
}
```

- [ ] **Step 2: Run tests — expect compilation failure**

```bash
./gradlew test --tests "*.EnrichmentServiceTest" 2>&1 | tail -10
```
Expected: compilation error.

- [ ] **Step 3: Implement EnrichmentService**

```java
package com.oshapovalov.openknowledgebase.service;

import com.oshapovalov.openknowledgebase.model.TaskStatusEnum;
import com.oshapovalov.openknowledgebase.service.EnrichmentContextBuilder.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

@Service
public class EnrichmentService {

    private static final Logger log = LoggerFactory.getLogger(EnrichmentService.class);

    private final TaskRegistry taskRegistry;
    private final EnrichmentContextBuilder contextBuilder;
    private final LlmClient llmClient;
    private final Executor enrichmentExecutor;

    public EnrichmentService(TaskRegistry taskRegistry,
                              EnrichmentContextBuilder contextBuilder,
                              LlmClient llmClient,
                              @Qualifier("enrichmentExecutor") Executor enrichmentExecutor) {
        this.taskRegistry = taskRegistry;
        this.contextBuilder = contextBuilder;
        this.llmClient = llmClient;
        this.enrichmentExecutor = enrichmentExecutor;
    }

    @Async("taskExecutor")
    public void enrichAsync(String taskId, String database) {
        taskRegistry.updateStatus(taskId, TaskStatusEnum.RUNNING);
        try {
            runPhase1Classes(taskId, database);
            runPhase2MethodsAndFields(taskId, database);
            taskRegistry.updateStatus(taskId, TaskStatusEnum.COMPLETED);
        } catch (Throwable e) {
            log.error("[task={}] Enrichment failed: {}", taskId, e.getMessage(), e);
            taskRegistry.addError(taskId, "N/A", e.getMessage());
            taskRegistry.updateStatus(taskId, TaskStatusEnum.FAILED);
        }
    }

    private void runPhase1Classes(String taskId, String database) {
        List<String> fqns = contextBuilder.fetchUnprocessedClassFqns(database);
        taskRegistry.setClassesFound(taskId, fqns.size());
        log.info("[task={}] Phase 1: {} classes to enrich", taskId, fqns.size());

        List<CompletableFuture<Void>> futures = fqns.stream()
            .map(fqn -> CompletableFuture.runAsync(() -> enrichClass(taskId, fqn, database),
                enrichmentExecutor))
            .toList();

        CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();
        log.info("[task={}] Phase 1 complete", taskId);
    }

    private void runPhase2MethodsAndFields(String taskId, String database) {
        List<String> methodIds = contextBuilder.fetchUnprocessedMethodIds(database);
        List<String> fieldIds = contextBuilder.fetchUnprocessedFieldIds(database);
        taskRegistry.setMethodsFound(taskId, methodIds.size());
        taskRegistry.setFieldsFound(taskId, fieldIds.size());
        log.info("[task={}] Phase 2: {} methods, {} fields to enrich",
            taskId, methodIds.size(), fieldIds.size());

        List<CompletableFuture<Void>> futures = new java.util.ArrayList<>();
        methodIds.stream()
            .map(id -> CompletableFuture.runAsync(() -> enrichMethod(taskId, id, database),
                enrichmentExecutor))
            .forEach(futures::add);
        fieldIds.stream()
            .map(id -> CompletableFuture.runAsync(() -> enrichField(taskId, id, database),
                enrichmentExecutor))
            .forEach(futures::add);

        CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();
        log.info("[task={}] Phase 2 complete", taskId);
    }

    private void enrichClass(String taskId, String fqn, String database) {
        try {
            ClassEnrichmentContext ctx = contextBuilder.fetchClassContext(fqn, database);
            String prompt = contextBuilder.buildClassPrompt(ctx);
            String doc = llmClient.generateDocumentation(prompt);
            float[] embedding = llmClient.generateEmbedding(doc);
            contextBuilder.saveClassEnrichment(fqn, doc, embedding, database);
            taskRegistry.incrementClassesProcessed(taskId);
            log.debug("[task={}] Enriched class {}", taskId, fqn);
        } catch (Exception e) {
            log.warn("[task={}] Failed to enrich class {}: {}", taskId, fqn, e.getMessage());
            taskRegistry.addError(taskId, fqn, e.getMessage());
        }
    }

    private void enrichMethod(String taskId, String id, String database) {
        try {
            MethodEnrichmentContext ctx = contextBuilder.fetchMethodContext(id, database);
            String prompt = contextBuilder.buildMethodPrompt(ctx);
            String doc = llmClient.generateDocumentation(prompt);
            float[] embedding = llmClient.generateEmbedding(doc);
            contextBuilder.saveMethodEnrichment(id, doc, embedding, database);
            taskRegistry.incrementMethodsProcessed(taskId);
            log.debug("[task={}] Enriched method {}", taskId, id);
        } catch (Exception e) {
            log.warn("[task={}] Failed to enrich method {}: {}", taskId, id, e.getMessage());
            taskRegistry.addError(taskId, id, e.getMessage());
        }
    }

    private void enrichField(String taskId, String id, String database) {
        try {
            FieldEnrichmentContext ctx = contextBuilder.fetchFieldContext(id, database);
            String prompt = contextBuilder.buildFieldPrompt(ctx);
            String doc = llmClient.generateDocumentation(prompt);
            float[] embedding = llmClient.generateEmbedding(doc);
            contextBuilder.saveFieldEnrichment(id, doc, embedding, database);
            taskRegistry.incrementFieldsProcessed(taskId);
            log.debug("[task={}] Enriched field {}", taskId, id);
        } catch (Exception e) {
            log.warn("[task={}] Failed to enrich field {}: {}", taskId, id, e.getMessage());
            taskRegistry.addError(taskId, id, e.getMessage());
        }
    }
}
```

- [ ] **Step 4: Run tests — expect green**

```bash
./gradlew test --tests "*.EnrichmentServiceTest" 2>&1 | tail -10
```
Expected: BUILD SUCCESSFUL, 4 tests passed.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/com/oshapovalov/openknowledgebase/service/EnrichmentService.java \
        src/test/java/com/oshapovalov/openknowledgebase/service/EnrichmentServiceTest.java
git commit -m "feat: add EnrichmentService two-phase async pipeline"
```

---

## Task 7: EnrichmentController

REST endpoint that registers a task and kicks off the async pipeline.

**Files:**
- Create: `src/main/java/.../controller/EnrichmentController.java`
- Create: `src/test/java/.../controller/EnrichmentControllerTest.java`

**Interfaces:**
- Consumes: `TaskRegistry.createTask`, `EnrichmentService.enrichAsync`
- Produces: `POST /api/enrichment/run?database=neo4j` → `{ "taskId": "...", "status": "PENDING" }`

- [ ] **Step 1: Write failing tests for EnrichmentController**

```java
package com.oshapovalov.openknowledgebase.controller;

import com.oshapovalov.openknowledgebase.service.EnrichmentService;
import com.oshapovalov.openknowledgebase.service.TaskRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(EnrichmentController.class)
class EnrichmentControllerTest {

    @Autowired MockMvc mockMvc;
    @MockitoBean EnrichmentService enrichmentService;
    @MockitoBean TaskRegistry taskRegistry;

    @Test
    void postRun_noDatabase_defaultsToNeo4j() throws Exception {
        when(taskRegistry.createTask("ENRICHMENT", "N/A", "neo4j")).thenReturn("task-abc");

        mockMvc.perform(post("/api/enrichment/run"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.taskId").value("task-abc"))
            .andExpect(jsonPath("$.status").value("PENDING"));

        verify(enrichmentService).enrichAsync("task-abc", "neo4j");
    }

    @Test
    void postRun_withDatabase_usesSpecifiedDatabase() throws Exception {
        when(taskRegistry.createTask("ENRICHMENT", "N/A", "my-db")).thenReturn("task-xyz");

        mockMvc.perform(post("/api/enrichment/run")
                .param("database", "my-db"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.taskId").value("task-xyz"));

        verify(enrichmentService).enrichAsync("task-xyz", "my-db");
    }
}
```

- [ ] **Step 2: Run tests — expect compilation failure**

```bash
./gradlew test --tests "*.EnrichmentControllerTest" 2>&1 | tail -10
```
Expected: compilation error.

- [ ] **Step 3: Implement EnrichmentController**

```java
package com.oshapovalov.openknowledgebase.controller;

import com.oshapovalov.openknowledgebase.service.EnrichmentService;
import com.oshapovalov.openknowledgebase.service.TaskRegistry;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController
@RequestMapping("/api/enrichment")
public class EnrichmentController {

    private final EnrichmentService enrichmentService;
    private final TaskRegistry taskRegistry;

    public EnrichmentController(EnrichmentService enrichmentService, TaskRegistry taskRegistry) {
        this.enrichmentService = enrichmentService;
        this.taskRegistry = taskRegistry;
    }

    @PostMapping("/run")
    public ResponseEntity<Map<String, String>> run(
            @RequestParam(defaultValue = "neo4j") String database) {
        String taskId = taskRegistry.createTask("ENRICHMENT", "N/A", database);
        enrichmentService.enrichAsync(taskId, database);
        return ResponseEntity.ok(Map.of("taskId", taskId, "status", "PENDING"));
    }
}
```

- [ ] **Step 4: Run all tests — expect green**

```bash
./gradlew test 2>&1 | tail -20
```
Expected: BUILD SUCCESSFUL, all tests pass.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/com/oshapovalov/openknowledgebase/controller/EnrichmentController.java \
        src/test/java/com/oshapovalov/openknowledgebase/controller/EnrichmentControllerTest.java
git commit -m "feat: add EnrichmentController POST /api/enrichment/run"
```
