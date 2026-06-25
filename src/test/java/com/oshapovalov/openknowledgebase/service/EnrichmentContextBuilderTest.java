package com.oshapovalov.openknowledgebase.service;

import com.oshapovalov.openknowledgebase.service.EnrichmentContextBuilder.ClassEnrichmentContext;
import com.oshapovalov.openknowledgebase.service.EnrichmentContextBuilder.FieldEnrichmentContext;
import com.oshapovalov.openknowledgebase.service.EnrichmentContextBuilder.MethodEnrichmentContext;
import org.junit.jupiter.api.Test;
import org.springframework.data.neo4j.core.Neo4jClient;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class EnrichmentContextBuilderTest {

    private final EnrichmentContextBuilder builder =
        new EnrichmentContextBuilder(mock(Neo4jClient.class));

    @Test
    void buildClassPrompt_containsSimpleNameAndSourceCode() {
        ClassEnrichmentContext ctx = new ClassEnrichmentContext(
            "com.example.UserService", "UserService", "CLASS",
            "com.example", "public class UserService { }",
            List.of("BaseService"), List.of("UserRepo"), List.of("Service"),
            List.of("id: Long", "name: String")
        );

        String prompt = builder.buildClassPrompt(ctx);

        assertThat(prompt).contains("UserService");
        assertThat(prompt).contains("CLASS");
        assertThat(prompt).contains("com.example");
        assertThat(prompt).contains("BaseService");
        assertThat(prompt).contains("UserRepo");
        assertThat(prompt).contains("Service");
        assertThat(prompt).contains("public class UserService { }");
    }

    @Test
    void buildMethodPrompt_containsClassDocAndSignature() {
        MethodEnrichmentContext ctx = new MethodEnrichmentContext(
            "com.example.UserService#findById(Long)",
            "findById(Long id)",
            "public",
            "public User findById(Long id) { return repo.find(id); }",
            "com.example.User",
            "UserService",
            "CLASS",
            "Manages user accounts and persistence.",
            List.of("Transactional"),
            List.of("id: Long"),
            List.of("EntityNotFoundException")
        );

        String prompt = builder.buildMethodPrompt(ctx);

        assertThat(prompt).contains("findById(Long id)");
        assertThat(prompt).contains("UserService");
        assertThat(prompt).contains("Manages user accounts and persistence.");
        assertThat(prompt).contains("Transactional");
        assertThat(prompt).contains("public User findById(Long id)");
        assertThat(prompt).contains("id: Long");
        assertThat(prompt).contains("EntityNotFoundException");
    }

    @Test
    void buildFieldPrompt_containsClassDocAndFieldDetails() {
        FieldEnrichmentContext ctx = new FieldEnrichmentContext(
            "com.example.UserService#userRepository",
            "userRepository",
            "com.example.UserRepository",
            "private final",
            "UserService",
            "Manages user accounts and persistence.",
            List.of("Autowired")
        );

        String prompt = builder.buildFieldPrompt(ctx);

        assertThat(prompt).contains("userRepository");
        assertThat(prompt).contains("com.example.UserRepository");
        assertThat(prompt).contains("UserService");
        assertThat(prompt).contains("Manages user accounts and persistence.");
        assertThat(prompt).contains("Autowired");
    }
}
