package com.oshapovalov.openknowledgebase.controller;

import com.oshapovalov.openknowledgebase.service.JavaIndexingService;
import com.oshapovalov.openknowledgebase.service.TaskRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import java.nio.file.Path;
import java.util.List;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(JavaIndexingController.class)
class JavaIndexingControllerTest {
    @Autowired MockMvc mockMvc;
    @MockitoBean JavaIndexingService indexingService;
    @MockitoBean TaskRegistry taskRegistry;

    @TempDir
    Path tempDir;

    @Test
    void postIndexing_validPath_defaultsToNeo4jDatabase() throws Exception {
        String dir = tempDir.toAbsolutePath().toString();
        when(taskRegistry.createTask("JAVA_INDEXING", dir, "neo4j")).thenReturn("task-123");

        mockMvc.perform(post("/api/indexing/java")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"path\":\"" + dir + "\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.taskId").value("task-123"))
            .andExpect(jsonPath("$.status").value("PENDING"));

        verify(indexingService).indexAsync("task-123", dir, List.of(), "neo4j");
    }

    @Test
    void postIndexing_withDatabase_usesSpecifiedDatabase() throws Exception {
        String dir = tempDir.toAbsolutePath().toString();
        when(taskRegistry.createTask("JAVA_INDEXING", dir, "my-db")).thenReturn("task-456");

        mockMvc.perform(post("/api/indexing/java")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"path\":\"" + dir + "\", \"database\": \"my-db\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.taskId").value("task-456"));

        verify(indexingService).indexAsync("task-456", dir, List.of(), "my-db");
    }

    @Test
    void postIndexing_emptyPath_returns400() throws Exception {
        mockMvc.perform(post("/api/indexing/java")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"path\":\"\"}"))
            .andExpect(status().isBadRequest());
    }
}
