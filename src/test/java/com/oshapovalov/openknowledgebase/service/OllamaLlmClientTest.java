package com.oshapovalov.openknowledgebase.service;

import com.oshapovalov.openknowledgebase.config.EnrichmentProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class OllamaLlmClientTest {

    private MockRestServiceServer server;
    private OllamaLlmClient client;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        EnrichmentProperties props = new EnrichmentProperties();
        props.getOllama().setBaseUrl("http://localhost:11434");
        props.getOllama().setDocumentationModel("llama3");
        props.getOllama().setEmbeddingModel("nomic-embed-text");
        client = new OllamaLlmClient(builder, props);
    }

    @Test
    void generateDocumentation_returnsResponseField() {
        server.expect(requestTo("http://localhost:11434/api/generate"))
            .andExpect(method(org.springframework.http.HttpMethod.POST))
            .andRespond(withSuccess(
                "{\"response\":\"This class manages user accounts.\"}",
                MediaType.APPLICATION_JSON));

        String result = client.generateDocumentation("Document this class: ...");

        assertThat(result).isEqualTo("This class manages user accounts.");
        server.verify();
    }

    @Test
    void generateEmbedding_returnsFloatArray() {
        server.expect(requestTo("http://localhost:11434/api/embeddings"))
            .andExpect(method(org.springframework.http.HttpMethod.POST))
            .andRespond(withSuccess(
                "{\"embedding\":[0.1,0.2,0.3]}",
                MediaType.APPLICATION_JSON));

        float[] result = client.generateEmbedding("Some documentation text");

        assertThat(result).hasSize(3);
        assertThat(result[0]).isEqualTo(0.1f, org.assertj.core.data.Offset.offset(0.001f));
        assertThat(result[1]).isEqualTo(0.2f, org.assertj.core.data.Offset.offset(0.001f));
        assertThat(result[2]).isEqualTo(0.3f, org.assertj.core.data.Offset.offset(0.001f));
        server.verify();
    }
}
