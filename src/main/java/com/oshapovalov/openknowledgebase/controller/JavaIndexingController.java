package com.oshapovalov.openknowledgebase.controller;

import com.oshapovalov.openknowledgebase.service.JavaIndexingService;
import com.oshapovalov.openknowledgebase.service.TaskRegistry;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.nio.file.Path;
import java.nio.file.Paths;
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
        Path resolved = Paths.get(request.path()).toAbsolutePath().normalize();
        if (!resolved.toFile().exists() || !resolved.toFile().isDirectory()) {
            return ResponseEntity.badRequest()
                .body(Map.of("error", "Path does not exist or is not a directory"));
        }
        String normalizedPath = resolved.toString();
        String taskId = taskRegistry.createTask("JAVA_INDEXING", normalizedPath);
        indexingService.indexAsync(taskId, normalizedPath);
        return ResponseEntity.ok(Map.of("taskId", taskId, "status", "PENDING"));
    }

    public record IndexRequest(@NotBlank String path) {}
}
