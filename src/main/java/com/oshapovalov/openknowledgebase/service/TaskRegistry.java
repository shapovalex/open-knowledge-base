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

    public String createTask(String type, String path) {
        String taskId = UUID.randomUUID().toString();
        tasks.put(taskId, new Holder(taskId, type, path));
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
        final String taskId, type, path;
        final Instant createdAt = Instant.now();
        volatile Instant updatedAt = Instant.now();
        volatile TaskStatusEnum status = TaskStatusEnum.PENDING;
        volatile int filesFound, filesProcessed;
        final List<TaskError> errors = Collections.synchronizedList(new ArrayList<>());

        Holder(String taskId, String type, String path) {
            this.taskId = taskId; this.type = type; this.path = path;
        }

        TaskStatus snapshot() {
            return new TaskStatus(taskId, type, status, path,
                createdAt, updatedAt, filesFound, filesProcessed,
                List.copyOf(errors));
        }
    }
}
