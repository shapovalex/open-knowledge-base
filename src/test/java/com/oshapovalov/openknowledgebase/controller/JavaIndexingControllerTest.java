package com.oshapovalov.openknowledgebase.controller;

import com.oshapovalov.openknowledgebase.service.JavaIndexingService;
import com.oshapovalov.openknowledgebase.service.TaskRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(JavaIndexingController.class)
class JavaIndexingControllerTest {
    @Autowired MockMvc mockMvc;
    @MockitoBean JavaIndexingService indexingService;
    @MockitoBean TaskRegistry taskRegistry;

    @Test
    void postIndexing_validPath_returnsTaskId() throws Exception {
        when(taskRegistry.createTask("JAVA_INDEXING", "/some/path")).thenReturn("task-123");

        mockMvc.perform(post("/api/indexing/java")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"path\":\"/some/path\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.taskId").value("task-123"))
            .andExpect(jsonPath("$.status").value("PENDING"));

        verify(indexingService).indexAsync("task-123", "/some/path");
    }

    @Test
    void postIndexing_emptyPath_returns400() throws Exception {
        mockMvc.perform(post("/api/indexing/java")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"path\":\"\"}"))
            .andExpect(status().isBadRequest());
    }
}
