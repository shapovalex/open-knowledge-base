package com.oshapovalov.openknowledgebase;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableAsync;

@SpringBootApplication
@EnableAsync
public class OpenKnowledgeBaseApplication {
    public static void main(String[] args) {
        SpringApplication.run(OpenKnowledgeBaseApplication.class, args);
    }
}
