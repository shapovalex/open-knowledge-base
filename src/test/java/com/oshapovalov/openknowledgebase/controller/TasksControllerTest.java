package com.oshapovalov.openknowledgebase.controller;

import com.oshapovalov.openknowledgebase.model.TaskStatus;
import com.oshapovalov.openknowledgebase.model.TaskStatusEnum;
import com.oshapovalov.openknowledgebase.service.TaskRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(TasksController.class)
class TasksControllerTest {
    @Autowired MockMvc mockMvc;
    @MockitoBean TaskRegistry taskRegistry;

    @Test
    void getTasks_returnsAllTasks() throws Exception {
        when(taskRegistry.getAllTasks()).thenReturn(List.of(
            new TaskStatus("id-1", "JAVA_INDEXING", TaskStatusEnum.COMPLETED, "/path",
                "neo4j", Instant.now(), Instant.now(), 10, 10, 0, 0, 0, 0, 0, 0, List.of())
        ));
        mockMvc.perform(get("/api/tasks"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].taskId").value("id-1"))
            .andExpect(jsonPath("$[0].status").value("COMPLETED"))
            .andExpect(jsonPath("$[0].filesFound").value(10));
    }

    @Test
    void getTaskById_knownId_returnsTask() throws Exception {
        when(taskRegistry.getTask("id-1")).thenReturn(Optional.of(
            new TaskStatus("id-1", "JAVA_INDEXING", TaskStatusEnum.RUNNING, "/path",
                "neo4j", Instant.now(), Instant.now(), 5, 2, 0, 0, 0, 0, 0, 0, List.of())
        ));
        mockMvc.perform(get("/api/tasks/id-1"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("RUNNING"))
            .andExpect(jsonPath("$.filesProcessed").value(2));
    }

    @Test
    void getTaskById_unknownId_returns404() throws Exception {
        when(taskRegistry.getTask("bad-id")).thenReturn(Optional.empty());
        mockMvc.perform(get("/api/tasks/bad-id"))
            .andExpect(status().isNotFound());
    }
}
