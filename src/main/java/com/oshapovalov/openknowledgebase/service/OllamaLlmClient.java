package com.oshapovalov.openknowledgebase.service;

import com.oshapovalov.openknowledgebase.config.EnrichmentProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import java.util.List;
import java.util.Map;

@Component
@ConditionalOnProperty(name = "enrichment.provider", havingValue = "ollama", matchIfMissing = true)
public class OllamaLlmClient implements LlmClient {

    private final RestClient restClient;
    private final String documentationModel;
    private final String embeddingModel;

    public OllamaLlmClient(RestClient.Builder builder, EnrichmentProperties props) {
        EnrichmentProperties.Ollama cfg = props.getOllama();
        this.documentationModel = cfg.getDocumentationModel();
        this.embeddingModel = cfg.getEmbeddingModel();
        this.restClient = builder.baseUrl(cfg.getBaseUrl()).build();
    }

    @Override
    @SuppressWarnings("unchecked")
    public String generateDocumentation(String prompt) {
        Map<String, Object> response = restClient.post()
            .uri("/api/generate")
            .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
            .body(Map.of("model", documentationModel, "prompt", prompt, "stream", false))
            .retrieve()
            .body(Map.class);
        return (String) response.get("response");
    }

    @Override
    @SuppressWarnings("unchecked")
    public float[] generateEmbedding(String text) {
        Map<String, Object> response = restClient.post()
            .uri("/api/embeddings")
            .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
            .body(Map.of("model", embeddingModel, "prompt", text))
            .retrieve()
            .body(Map.class);
        List<Number> raw = (List<Number>) response.get("embedding");
        float[] result = new float[raw.size()];
        for (int i = 0; i < raw.size(); i++) result[i] = raw.get(i).floatValue();
        return result;
    }
}
