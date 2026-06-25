package com.oshapovalov.openknowledgebase.service;

import com.oshapovalov.openknowledgebase.config.EnrichmentProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import java.util.List;
import java.util.Map;

@Component
@ConditionalOnProperty(name = "enrichment.provider", havingValue = "openai")
public class OpenAiLlmClient implements LlmClient {

    private final RestClient restClient;
    private final String documentationModel;
    private final String embeddingModel;

    public OpenAiLlmClient(RestClient.Builder builder, EnrichmentProperties props) {
        EnrichmentProperties.Openai cfg = props.getOpenai();
        this.documentationModel = cfg.getDocumentationModel();
        this.embeddingModel = cfg.getEmbeddingModel();
        this.restClient = builder
            .baseUrl("https://api.openai.com")
            .defaultHeader("Authorization", "Bearer " + cfg.getApiKey())
            .build();
    }

    @Override
    @SuppressWarnings("unchecked")
    public String generateDocumentation(String prompt) {
        Map<String, Object> response = restClient.post()
            .uri("/v1/chat/completions")
            .contentType(MediaType.APPLICATION_JSON)
            .body(Map.of(
                "model", documentationModel,
                "messages", List.of(Map.of("role", "user", "content", prompt))
            ))
            .retrieve()
            .body(Map.class);
        List<Map<String, Object>> choices = (List<Map<String, Object>>) response.get("choices");
        Map<String, Object> message = (Map<String, Object>) choices.get(0).get("message");
        return (String) message.get("content");
    }

    @Override
    @SuppressWarnings("unchecked")
    public float[] generateEmbedding(String text) {
        Map<String, Object> response = restClient.post()
            .uri("/v1/embeddings")
            .contentType(MediaType.APPLICATION_JSON)
            .body(Map.of("model", embeddingModel, "input", text))
            .retrieve()
            .body(Map.class);
        List<Map<String, Object>> data = (List<Map<String, Object>>) response.get("data");
        List<Number> raw = (List<Number>) data.get(0).get("embedding");
        float[] result = new float[raw.size()];
        for (int i = 0; i < raw.size(); i++) result[i] = raw.get(i).floatValue();
        return result;
    }
}
