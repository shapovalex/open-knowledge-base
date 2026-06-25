package com.oshapovalov.openknowledgebase.controller;

import com.oshapovalov.openknowledgebase.service.EnrichmentService;
import com.oshapovalov.openknowledgebase.service.TaskRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(EnrichmentController.class)
class EnrichmentControllerTest {

    @Autowired MockMvc mockMvc;
    @MockitoBean EnrichmentService enrichmentService;
    @MockitoBean TaskRegistry taskRegistry;

    @Test
    void postRun_noDatabase_defaultsToNeo4j() throws Exception {
        when(taskRegistry.createTask("ENRICHMENT", "N/A", "neo4j")).thenReturn("task-abc");

        mockMvc.perform(post("/api/enrichment/run"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.taskId").value("task-abc"))
            .andExpect(jsonPath("$.status").value("PENDING"));

        verify(enrichmentService).enrichAsync("task-abc", "neo4j");
    }

    @Test
    void postRun_withDatabase_usesSpecifiedDatabase() throws Exception {
        when(taskRegistry.createTask("ENRICHMENT", "N/A", "my-db")).thenReturn("task-xyz");

        mockMvc.perform(post("/api/enrichment/run")
                .param("database", "my-db"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.taskId").value("task-xyz"));

        verify(enrichmentService).enrichAsync("task-xyz", "my-db");
    }
}
