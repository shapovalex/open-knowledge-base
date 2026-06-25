package com.oshapovalov.openknowledgebase.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.stereotype.Component;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Component
public class EnrichmentContextBuilder {

    private static final Logger log = LoggerFactory.getLogger(EnrichmentContextBuilder.class);

    private final Neo4jClient neo4jClient;

    public EnrichmentContextBuilder(Neo4jClient neo4jClient) {
        this.neo4jClient = neo4jClient;
    }

    // ── Context POJOs ──────────────────────────────────────────────────────────

    public record ClassEnrichmentContext(
        String fqn, String simpleName, String kind, String packageName,
        String sourceCode, List<String> superclasses, List<String> interfaces,
        List<String> annotations, List<String> fields
    ) {}

    public record MethodEnrichmentContext(
        String id, String signature, String modifiers, String sourceCode,
        String returnTypeFqn, String className, String classKind, String classDoc,
        List<String> annotations, List<String> parameters, List<String> thrownExceptions
    ) {}

    public record FieldEnrichmentContext(
        String id, String name, String typeFqn, String modifiers,
        String className, String classDoc, List<String> annotations
    ) {}

    // ── Fetch unprocessed IDs ──────────────────────────────────────────────────

    public List<String> fetchUnprocessedClassFqns(String database) {
        Collection<Map<String, Object>> rows = neo4jClient
            .query("MATCH (c:JavaClass) WHERE c.resolved = true AND c.documentation IS NULL " +
                   "RETURN c.fullyQualifiedName AS fqn")
            .in(database).fetch().all();
        return rows.stream().map(r -> (String) r.get("fqn")).toList();
    }

    public List<String> fetchUnprocessedMethodIds(String database) {
        Collection<Map<String, Object>> rows = neo4jClient
            .query("MATCH (m:JavaMethod) WHERE m.documentation IS NULL RETURN m.id AS id")
            .in(database).fetch().all();
        return rows.stream().map(r -> (String) r.get("id")).toList();
    }

    public List<String> fetchUnprocessedFieldIds(String database) {
        Collection<Map<String, Object>> rows = neo4jClient
            .query("MATCH (f:JavaField) WHERE f.documentation IS NULL RETURN f.id AS id")
            .in(database).fetch().all();
        return rows.stream().map(r -> (String) r.get("id")).toList();
    }

    // ── Fetch context ──────────────────────────────────────────────────────────

    public ClassEnrichmentContext fetchClassContext(String fqn, String database) {
        Optional<Map<String, Object>> row = neo4jClient.query("""
            MATCH (c:JavaClass {fullyQualifiedName: $fqn})
            OPTIONAL MATCH (c)-[:EXTENDS]->(sup:JavaClass)
            OPTIONAL MATCH (c)-[:IMPLEMENTS]->(iface:JavaClass)
            OPTIONAL MATCH (c)-[:ANNOTATED_WITH]->(ann:JavaClass)
            OPTIONAL MATCH (c)-[:HAS_FIELD]->(f:JavaField)
            OPTIONAL MATCH (c)-[:IN_PACKAGE]->(p:JavaPackage)
            RETURN c.simpleName AS simpleName, c.kind AS kind,
                   c.sourceCode AS sourceCode,
                   collect(DISTINCT sup.simpleName) AS superclasses,
                   collect(DISTINCT iface.simpleName) AS interfaces,
                   collect(DISTINCT ann.simpleName) AS annotations,
                   collect(DISTINCT (f.name + ': ' + f.typeFqn)) AS fields,
                   p.name AS package
            """)
            .in(database).bindAll(Map.of("fqn", fqn)).fetch().first();
        if (row.isEmpty()) {
            log.warn("No context found for class {}", fqn);
            return new ClassEnrichmentContext(fqn, fqn, "CLASS", "", "", List.of(), List.of(), List.of(), List.of());
        }
        Map<String, Object> r = row.get();
        return new ClassEnrichmentContext(
            fqn,
            str(r, "simpleName"),
            str(r, "kind"),
            str(r, "package"),
            str(r, "sourceCode"),
            strings(r, "superclasses"),
            strings(r, "interfaces"),
            strings(r, "annotations"),
            strings(r, "fields")
        );
    }

    public MethodEnrichmentContext fetchMethodContext(String id, String database) {
        Optional<Map<String, Object>> row = neo4jClient.query("""
            MATCH (c:JavaClass)-[:HAS_METHOD]->(m:JavaMethod {id: $id})
            OPTIONAL MATCH (m)-[:ANNOTATED_WITH]->(ann:JavaClass)
            OPTIONAL MATCH (m)-[:ACCEPTS]->(param:JavaParameter)
            OPTIONAL MATCH (m)-[:THROWS]->(thrown:JavaClass)
            RETURN m.signature AS signature, m.modifiers AS modifiers,
                   m.sourceCode AS sourceCode, m.returnTypeFqn AS returnTypeFqn,
                   c.documentation AS classDoc, c.simpleName AS className, c.kind AS classKind,
                   collect(distinct ann.simpleName) AS annotations,
                   collect(distinct param.name + ': ' + param.typeFqn) AS parameters,
                   collect(distinct thrown.simpleName) AS thrownExceptions
            """)
            .in(database).bindAll(Map.of("id", id)).fetch().first();
        if (row.isEmpty()) {
            log.warn("No context found for method {}", id);
            return new MethodEnrichmentContext(id, id, "", "", "", "", "CLASS", "", List.of(), List.of(), List.of());
        }
        Map<String, Object> r = row.get();
        return new MethodEnrichmentContext(
            id,
            str(r, "signature"),
            str(r, "modifiers"),
            str(r, "sourceCode"),
            str(r, "returnTypeFqn"),
            str(r, "className"),
            str(r, "classKind"),
            str(r, "classDoc"),
            strings(r, "annotations"),
            strings(r, "parameters"),
            strings(r, "thrownExceptions")
        );
    }

    public FieldEnrichmentContext fetchFieldContext(String id, String database) {
        Optional<Map<String, Object>> row = neo4jClient.query("""
            MATCH (c:JavaClass)-[:HAS_FIELD]->(f:JavaField {id: $id})
            OPTIONAL MATCH (f)-[:ANNOTATED_WITH]->(ann:JavaClass)
            RETURN f.name AS name, f.typeFqn AS typeFqn, f.modifiers AS modifiers,
                   c.documentation AS classDoc, c.simpleName AS className,
                   collect(DISTINCT ann.simpleName) AS annotations
            """)
            .in(database).bindAll(Map.of("id", id)).fetch().first();
        if (row.isEmpty()) {
            log.warn("No context found for field {}", id);
            return new FieldEnrichmentContext(id, id, "", "", "", "", List.of());
        }
        Map<String, Object> r = row.get();
        return new FieldEnrichmentContext(
            id,
            str(r, "name"),
            str(r, "typeFqn"),
            str(r, "modifiers"),
            str(r, "className"),
            str(r, "classDoc"),
            strings(r, "annotations")
        );
    }

    // ── Prompt builders ────────────────────────────────────────────────────────

    public String buildClassPrompt(ClassEnrichmentContext ctx) {
        StringBuilder sb = new StringBuilder();
        sb.append("Generate concise technical documentation for the following Java ")
          .append(ctx.kind()).append(".\n")
          .append("Describe its purpose, key responsibilities, and notable design decisions.\n")
          .append("Respond with plain text only — no markdown headers.\n\n")
          .append("Name: ").append(ctx.simpleName()).append(" (").append(ctx.kind()).append(")\n")
          .append("Package: ").append(ctx.packageName()).append("\n");
        if (!ctx.superclasses().isEmpty())
            sb.append("Extends: ").append(String.join(", ", ctx.superclasses())).append("\n");
        if (!ctx.interfaces().isEmpty())
            sb.append("Implements: ").append(String.join(", ", ctx.interfaces())).append("\n");
        if (!ctx.annotations().isEmpty())
            sb.append("Annotations: ").append(String.join(", ", ctx.annotations())).append("\n");
        if (!ctx.fields().isEmpty())
            sb.append("Fields: ").append(String.join("; ", ctx.fields())).append("\n");
        sb.append("\nSource code:\n").append(ctx.sourceCode());
        return sb.toString();
    }

    public String buildMethodPrompt(MethodEnrichmentContext ctx) {
        StringBuilder sb = new StringBuilder();
        sb.append("Generate concise technical documentation for the following Java method.\n")
          .append("Describe its purpose, parameters, return value, and notable behavior.\n")
          .append("Respond with plain text only — no markdown headers.\n\n")
          .append("Class: ").append(ctx.className()).append(" (").append(ctx.classKind()).append(")\n");
        if (ctx.classDoc() != null && !ctx.classDoc().isBlank())
            sb.append("Class documentation: ").append(ctx.classDoc()).append("\n");
        sb.append("Method: ").append(ctx.signature()).append("\n")
          .append("Modifiers: ").append(ctx.modifiers()).append("\n");
        if (!ctx.annotations().isEmpty())
            sb.append("Annotations: ").append(String.join(", ", ctx.annotations())).append("\n");
        if (!ctx.parameters().isEmpty())
            sb.append("Parameters: ").append(String.join(", ", ctx.parameters())).append("\n");
        if (!ctx.thrownExceptions().isEmpty())
            sb.append("Throws: ").append(String.join(", ", ctx.thrownExceptions())).append("\n");
        sb.append("\nSource code:\n").append(ctx.sourceCode());
        return sb.toString();
    }

    public String buildFieldPrompt(FieldEnrichmentContext ctx) {
        StringBuilder sb = new StringBuilder();
        sb.append("Generate concise technical documentation for the following Java field.\n")
          .append("Describe its purpose and usage within the class.\n")
          .append("Respond with plain text only — no markdown headers.\n\n")
          .append("Class: ").append(ctx.className()).append("\n");
        if (ctx.classDoc() != null && !ctx.classDoc().isBlank())
            sb.append("Class documentation: ").append(ctx.classDoc()).append("\n");
        sb.append("Field: ").append(ctx.name()).append(": ").append(ctx.typeFqn()).append("\n")
          .append("Modifiers: ").append(ctx.modifiers()).append("\n");
        if (!ctx.annotations().isEmpty())
            sb.append("Annotations: ").append(String.join(", ", ctx.annotations())).append("\n");
        return sb.toString();
    }

    // ── Save enrichment ────────────────────────────────────────────────────────

    public void saveClassEnrichment(String fqn, String doc, float[] embedding, String database) {
        neo4jClient.query(
            "MATCH (c:JavaClass {fullyQualifiedName: $fqn}) SET c.documentation = $doc, c.embedding = $embedding")
            .in(database)
            .bindAll(Map.of("fqn", fqn, "doc", doc, "embedding", toDoubleList(embedding)))
            .run();
    }

    public void saveMethodEnrichment(String id, String doc, float[] embedding, String database) {
        neo4jClient.query(
            "MATCH (m:JavaMethod {id: $id}) SET m.documentation = $doc, m.embedding = $embedding")
            .in(database)
            .bindAll(Map.of("id", id, "doc", doc, "embedding", toDoubleList(embedding)))
            .run();
    }

    public void saveFieldEnrichment(String id, String doc, float[] embedding, String database) {
        neo4jClient.query(
            "MATCH (f:JavaField {id: $id}) SET f.documentation = $doc, f.embedding = $embedding")
            .in(database)
            .bindAll(Map.of("id", id, "doc", doc, "embedding", toDoubleList(embedding)))
            .run();
    }

    // ── Helpers ────────────────────────────────────────────────────────────────

    private static String str(Map<String, Object> row, String key) {
        Object val = row.get(key);
        return val == null ? "" : val.toString();
    }

    @SuppressWarnings("unchecked")
    private static List<String> strings(Map<String, Object> row, String key) {
        Object val = row.get(key);
        if (val instanceof List<?> list) return list.stream().map(Object::toString).toList();
        return List.of();
    }

    private static List<Double> toDoubleList(float[] arr) {
        double[] d = new double[arr.length];
        for (int i = 0; i < arr.length; i++) d[i] = arr[i];
        return java.util.Arrays.stream(d).boxed().toList();
    }
}
