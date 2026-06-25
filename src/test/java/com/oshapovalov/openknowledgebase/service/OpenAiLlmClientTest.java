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

class OpenAiLlmClientTest {

    private MockRestServiceServer server;
    private OpenAiLlmClient client;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        EnrichmentProperties props = new EnrichmentProperties();
        props.getOpenai().setApiKey("test-key");
        props.getOpenai().setDocumentationModel("gpt-4o-mini");
        props.getOpenai().setEmbeddingModel("text-embedding-3-small");
        client = new OpenAiLlmClient(builder, props);
    }

    @Test
    void generateDocumentation_returnsContent() {
        server.expect(requestTo("https://api.openai.com/v1/chat/completions"))
            .andExpect(method(org.springframework.http.HttpMethod.POST))
            .andExpect(header("Authorization", "Bearer test-key"))
            .andRespond(withSuccess("""
                {"choices":[{"message":{"content":"Handles HTTP requests."}}]}
                """, MediaType.APPLICATION_JSON));

        String result = client.generateDocumentation("Document this: ...");

        assertThat(result).isEqualTo("Handles HTTP requests.");
        server.verify();
    }

    @Test
    void generateEmbedding_returnsFloatArray() {
        server.expect(requestTo("https://api.openai.com/v1/embeddings"))
            .andExpect(method(org.springframework.http.HttpMethod.POST))
            .andExpect(header("Authorization", "Bearer test-key"))
            .andRespond(withSuccess("""
                {"data":[{"embedding":[0.5,0.6]}]}
                """, MediaType.APPLICATION_JSON));

        float[] result = client.generateEmbedding("Some text");

        assertThat(result).hasSize(2);
        assertThat(result[0]).isEqualTo(0.5f, org.assertj.core.data.Offset.offset(0.001f));
        server.verify();
    }
}
