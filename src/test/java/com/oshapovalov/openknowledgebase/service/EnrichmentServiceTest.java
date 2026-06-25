package com.oshapovalov.openknowledgebase.service;

import com.oshapovalov.openknowledgebase.model.TaskStatusEnum;
import com.oshapovalov.openknowledgebase.service.EnrichmentContextBuilder.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.concurrent.Executor;
import org.mockito.InOrder;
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

        InOrder order = inOrder(taskRegistry);
        order.verify(taskRegistry).updateStatus("task-1", TaskStatusEnum.RUNNING);
        order.verify(taskRegistry).updateStatus("task-1", TaskStatusEnum.COMPLETED);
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
        // Phase 1 must complete (saveClassEnrichment) before Phase 2 starts (fetchUnprocessedMethodIds)
        InOrder order = inOrder(contextBuilder);
        order.verify(contextBuilder).saveClassEnrichment(any(), any(), any(), any());
        order.verify(contextBuilder).fetchUnprocessedMethodIds(any());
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
            "Foo", "CLASS", "Foo does things.", List.of(), List.of(), List.of());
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
