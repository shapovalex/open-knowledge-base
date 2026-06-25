package com.oshapovalov.openknowledgebase.controller;

import com.oshapovalov.openknowledgebase.service.JavaIndexingService;
import com.oshapovalov.openknowledgebase.service.TaskRegistry;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController
@RequestMapping("/api/indexing/java")
public class JavaIndexingController {
    private final JavaIndexingService indexingService;
    private final TaskRegistry taskRegistry;

    public JavaIndexingController(JavaIndexingService indexingService,
                                   TaskRegistry taskRegistry) {
        this.indexingService = indexingService;
        this.taskRegistry = taskRegistry;
    }

    @PostMapping
    public ResponseEntity<Map<String, String>> startIndexing(
            @Valid @RequestBody IndexRequest request) {
        String taskId = taskRegistry.createTask("JAVA_INDEXING", request.path());
        indexingService.indexAsync(taskId, request.path());
        return ResponseEntity.ok(Map.of("taskId", taskId, "status", "PENDING"));
    }

    public record IndexRequest(@NotBlank String path) {}
}
