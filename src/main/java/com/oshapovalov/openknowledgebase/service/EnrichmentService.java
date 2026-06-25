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

    @Async("enrichmentExecutor")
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
