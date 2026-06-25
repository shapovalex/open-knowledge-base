package com.oshapovalov.openknowledgebase.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "enrichment")
@Data
public class EnrichmentProperties {

    private String provider = "ollama";
    private int threadPoolSize = 2;
    private Ollama ollama = new Ollama();
    private Openai openai = new Openai();

    @Data
    public static class Ollama {
        private String baseUrl = "http://localhost:11434";
        private String documentationModel = "llama3";
        private String embeddingModel = "nomic-embed-text";
    }

    @Data
    public static class Openai {
        private String apiKey = "";
        private String documentationModel = "gpt-4o-mini";
        private String embeddingModel = "text-embedding-3-small";
    }
}
