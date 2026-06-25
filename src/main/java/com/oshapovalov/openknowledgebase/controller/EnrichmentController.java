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
