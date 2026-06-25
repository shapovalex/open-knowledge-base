package com.oshapovalov.openknowledgebase.controller;

import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/database")
public class DatabaseController {

    private final Neo4jClient neo4jClient;

    public DatabaseController(Neo4jClient neo4jClient) {
        this.neo4jClient = neo4jClient;
    }

    @DeleteMapping("/{database}")
    public ResponseEntity<Void> cleanDatabase(@PathVariable String database) {
        neo4jClient.query("MATCH (n) DETACH DELETE n").in(database).run();
        return ResponseEntity.noContent().build();
    }
}
