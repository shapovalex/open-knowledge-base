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
