package com.oshapovalov.openknowledgebase.controller;

import com.oshapovalov.openknowledgebase.model.TaskStatus;
import com.oshapovalov.openknowledgebase.service.TaskRegistry;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.util.List;

@RestController
@RequestMapping("/api/tasks")
public class TasksController {
    private final TaskRegistry taskRegistry;

    public TasksController(TaskRegistry taskRegistry) {
        this.taskRegistry = taskRegistry;
    }

    @GetMapping
    public List<TaskStatus> getAllTasks() {
        return taskRegistry.getAllTasks();
    }

    @GetMapping("/{id}")
    public ResponseEntity<TaskStatus> getTask(@PathVariable String id) {
        return taskRegistry.getTask(id)
            .map(ResponseEntity::ok)
            .orElse(ResponseEntity.notFound().build());
    }
}
