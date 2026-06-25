package com.oshapovalov.openknowledgebase.service;

public interface LlmClient {
    String generateDocumentation(String prompt);
    float[] generateEmbedding(String text);
}
