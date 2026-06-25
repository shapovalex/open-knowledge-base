package com.oshapovalov.openknowledgebase.service;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.resolution.TypeSolver;
import com.github.javaparser.symbolsolver.JavaSymbolSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.ClassLoaderTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver;
import com.oshapovalov.openknowledgebase.model.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Stream;

@Service
public class JavaIndexingService {

    private static final Logger log = LoggerFactory.getLogger(JavaIndexingService.class);

    private final TaskRegistry taskRegistry;
    private final JavaParserService javaParserService;
    private final Neo4jClient neo4jClient;

    public JavaIndexingService(TaskRegistry taskRegistry,
                                JavaParserService javaParserService,
                                Neo4jClient neo4jClient) {
        this.taskRegistry = taskRegistry;
        this.javaParserService = javaParserService;
        this.neo4jClient = neo4jClient;
    }

    @Async("taskExecutor")
    public void indexAsync(String taskId, String path) {
        taskRegistry.updateStatus(taskId, TaskStatusEnum.RUNNING);
        try {
            List<File> javaFiles = collectJavaFiles(path);
            taskRegistry.setFilesFound(taskId, javaFiles.size());

            List<Path> sourceRoots = detectSourceRoots(path);
            List<Path> classDirs   = detectClassDirectories(path);
            TypeSolver typeSolver  = buildTypeSolver(sourceRoots, classDirs, getClass().getClassLoader());
            ParserConfiguration parserConfig = new ParserConfiguration()
                .setSymbolResolver(new JavaSymbolSolver(typeSolver));
            JavaParser parser = new JavaParser(parserConfig);

            Map<String, JavaClassNode> classIndex = new LinkedHashMap<>();
            for (File file : javaFiles) {
                try {
                    List<JavaClassNode> parsed = javaParserService.parseFile(file, parser);
                    for (JavaClassNode cls : parsed) {
                        classIndex.put(cls.getFullyQualifiedName(), cls);
                    }
                    taskRegistry.incrementFilesProcessed(taskId);
                } catch (Exception e) {
                    log.warn("Failed to parse {}: {}", file.getName(), e.getMessage());
                    taskRegistry.addError(taskId, file.getName(), e.getMessage());
                }
            }

            writeToNeo4j(classIndex);

            TaskStatusEnum finalStatus = classIndex.isEmpty() && !javaFiles.isEmpty()
                ? TaskStatusEnum.FAILED : TaskStatusEnum.COMPLETED;
            taskRegistry.updateStatus(taskId, finalStatus);

        } catch (Exception e) {
            log.error("Indexing failed for task {}", taskId, e);
            taskRegistry.addError(taskId, "N/A", e.getMessage());
            taskRegistry.updateStatus(taskId, TaskStatusEnum.FAILED);
        }
    }

    private List<File> collectJavaFiles(String path) throws Exception {
        try (Stream<Path> walk = Files.walk(Paths.get(path))) {
            return walk.filter(p -> p.toString().endsWith(".java"))
                .map(Path::toFile)
                .toList();
        }
    }

    private void writeToNeo4j(Map<String, JavaClassNode> classIndex) {
        // Collect all referenced type FQNs to create stubs for external types
        Set<String> allReferencedFqns = new HashSet<>();
        for (JavaClassNode cls : classIndex.values()) {
            if (cls.getSuperClassFqn() != null) allReferencedFqns.add(cls.getSuperClassFqn());
            allReferencedFqns.addAll(cls.getInterfaceFqns());
            allReferencedFqns.addAll(cls.getAnnotationFqns());
            for (JavaMethodNode m : cls.getMethods()) {
                if (m.getReturnTypeFqn() != null) allReferencedFqns.add(m.getReturnTypeFqn());
                m.getParameters().forEach(p -> allReferencedFqns.add(p.typeFqn()));
                allReferencedFqns.addAll(m.getExceptionFqns());
                allReferencedFqns.addAll(m.getAnnotationFqns());
            }
            for (JavaFieldNode f : cls.getFields()) {
                if (f.getTypeFqn() != null) allReferencedFqns.add(f.getTypeFqn());
                allReferencedFqns.addAll(f.getAnnotationFqns());
            }
        }

        // Phase 1: merge all JavaClass nodes (resolved + stubs)
        List<Map<String, Object>> classRows = new ArrayList<>();
        for (JavaClassNode cls : classIndex.values()) {
            classRows.add(Map.of(
                "fqn", cls.getFullyQualifiedName(),
                "simpleName", cls.getSimpleName(),
                "kind", cls.getKind().name(),
                "sourceCode", Objects.requireNonNullElse(cls.getSourceCode(), ""),
                "filePath", Objects.requireNonNullElse(cls.getFilePath(), ""),
                "resolved", true
            ));
        }
        for (String fqn : allReferencedFqns) {
            if (!classIndex.containsKey(fqn)) {
                int dot = fqn.lastIndexOf('.');
                classRows.add(Map.of(
                    "fqn", fqn,
                    "simpleName", dot >= 0 ? fqn.substring(dot + 1) : fqn,
                    "kind", "CLASS",
                    "sourceCode", "",
                    "filePath", "",
                    "resolved", false
                ));
            }
        }
        if (!classRows.isEmpty()) {
            neo4jClient.query("""
                UNWIND $classes AS c
                MERGE (n:JavaClass {fullyQualifiedName: c.fqn})
                ON CREATE SET n.simpleName = c.simpleName, n.kind = c.kind,
                              n.sourceCode = c.sourceCode, n.filePath = c.filePath,
                              n.resolved = c.resolved
                ON MATCH SET  n.simpleName = c.simpleName, n.kind = c.kind,
                              n.sourceCode = c.sourceCode, n.filePath = c.filePath,
                              n.resolved = CASE WHEN c.resolved THEN true ELSE n.resolved END
                """).bindAll(Map.of("classes", classRows)).run();
        }

        // Phase 2: merge JavaPackage nodes + IN_PACKAGE
        Set<String> packages = new HashSet<>();
        classIndex.values().stream()
            .map(c -> {
                String fqn = c.getFullyQualifiedName();
                int dot = fqn.lastIndexOf('.');
                return dot > 0 ? fqn.substring(0, dot) : null;
            })
            .filter(Objects::nonNull)
            .forEach(packages::add);
        if (!packages.isEmpty()) {
            neo4jClient.query("UNWIND $names AS name MERGE (:JavaPackage {name: name})")
                .bindAll(Map.of("names", packages.stream().toList())).run();
            for (JavaClassNode cls : classIndex.values()) {
                String fqn = cls.getFullyQualifiedName();
                int dot = fqn.lastIndexOf('.');
                if (dot > 0) {
                    neo4jClient.query("""
                        MATCH (c:JavaClass {fullyQualifiedName: $fqn})
                        MATCH (p:JavaPackage {name: $pkg})
                        MERGE (c)-[:IN_PACKAGE]->(p)
                        """).bindAll(Map.of("fqn", fqn, "pkg", fqn.substring(0, dot))).run();
                }
            }
        }

        // Phase 3: merge JavaMethod and JavaField nodes + HAS_METHOD, HAS_FIELD
        for (JavaClassNode cls : classIndex.values()) {
            if (!cls.getMethods().isEmpty()) {
                List<Map<String, Object>> methodRows = cls.getMethods().stream()
                    .map(m -> Map.<String, Object>of(
                        "id", m.getId(), "name", m.getName(),
                        "signature", m.getSignature(),
                        "modifiers", Objects.requireNonNullElse(m.getModifiers(), ""),
                        "sourceCode", Objects.requireNonNullElse(m.getSourceCode(), "")
                    )).toList();
                neo4jClient.query("""
                    UNWIND $methods AS m
                    MERGE (n:JavaMethod {id: m.id})
                    SET n.name = m.name, n.signature = m.signature,
                        n.modifiers = m.modifiers, n.sourceCode = m.sourceCode
                    """).bindAll(Map.of("methods", methodRows)).run();

                List<String> methodIds = cls.getMethods().stream().map(JavaMethodNode::getId).toList();
                neo4jClient.query("""
                    MATCH (c:JavaClass {fullyQualifiedName: $classFqn})
                    UNWIND $ids AS id
                    MATCH (m:JavaMethod {id: id})
                    MERGE (c)-[:HAS_METHOD]->(m)
                    """).bindAll(Map.of("classFqn", cls.getFullyQualifiedName(), "ids", methodIds)).run();
            }

            if (!cls.getFields().isEmpty()) {
                List<Map<String, Object>> fieldRows = cls.getFields().stream()
                    .map(f -> Map.<String, Object>of(
                        "id", f.getId(), "name", f.getName(),
                        "typeFqn", Objects.requireNonNullElse(f.getTypeFqn(), ""),
                        "modifiers", Objects.requireNonNullElse(f.getModifiers(), "")
                    )).toList();
                neo4jClient.query("""
                    UNWIND $fields AS f
                    MERGE (n:JavaField {id: f.id})
                    SET n.name = f.name, n.typeFqn = f.typeFqn, n.modifiers = f.modifiers
                    """).bindAll(Map.of("fields", fieldRows)).run();

                List<String> fieldIds = cls.getFields().stream().map(JavaFieldNode::getId).toList();
                neo4jClient.query("""
                    MATCH (c:JavaClass {fullyQualifiedName: $classFqn})
                    UNWIND $ids AS id
                    MATCH (f:JavaField {id: id})
                    MERGE (c)-[:HAS_FIELD]->(f)
                    """).bindAll(Map.of("classFqn", cls.getFullyQualifiedName(), "ids", fieldIds)).run();
            }
        }

        // Phase 4: cross-class relationships
        for (JavaClassNode cls : classIndex.values()) {
            String classFqn = cls.getFullyQualifiedName();

            if (cls.getSuperClassFqn() != null) {
                neo4jClient.query("""
                    MATCH (c:JavaClass {fullyQualifiedName: $from})
                    MATCH (s:JavaClass {fullyQualifiedName: $to})
                    MERGE (c)-[:EXTENDS]->(s)
                    """).bindAll(Map.of("from", classFqn, "to", cls.getSuperClassFqn())).run();
            }

            for (String ifaceFqn : cls.getInterfaceFqns()) {
                neo4jClient.query("""
                    MATCH (c:JavaClass {fullyQualifiedName: $from})
                    MATCH (i:JavaClass {fullyQualifiedName: $to})
                    MERGE (c)-[:IMPLEMENTS]->(i)
                    """).bindAll(Map.of("from", classFqn, "to", ifaceFqn)).run();
            }

            for (String annotFqn : cls.getAnnotationFqns()) {
                neo4jClient.query("""
                    MATCH (c:JavaClass {fullyQualifiedName: $from})
                    MATCH (a:JavaClass {fullyQualifiedName: $to})
                    MERGE (c)-[:ANNOTATED_WITH]->(a)
                    """).bindAll(Map.of("from", classFqn, "to", annotFqn)).run();
            }

            // ANNOTATED_WITH for methods
            for (JavaMethodNode method : cls.getMethods()) {
                for (String annotFqn : method.getAnnotationFqns()) {
                    neo4jClient.query("""
                        MATCH (m:JavaMethod {id: $methodId})
                        MATCH (a:JavaClass {fullyQualifiedName: $to})
                        MERGE (m)-[:ANNOTATED_WITH]->(a)
                        """).bindAll(Map.of("methodId", method.getId(), "to", annotFqn)).run();
                }
            }
            // ANNOTATED_WITH for fields
            for (JavaFieldNode field : cls.getFields()) {
                for (String annotFqn : field.getAnnotationFqns()) {
                    neo4jClient.query("""
                        MATCH (f:JavaField {id: $fieldId})
                        MATCH (a:JavaClass {fullyQualifiedName: $to})
                        MERGE (f)-[:ANNOTATED_WITH]->(a)
                        """).bindAll(Map.of("fieldId", field.getId(), "to", annotFqn)).run();
                }
            }

            for (JavaMethodNode method : cls.getMethods()) {
                if (method.getReturnTypeFqn() != null) {
                    neo4jClient.query("""
                        MATCH (m:JavaMethod {id: $methodId})
                        MATCH (t:JavaClass {fullyQualifiedName: $typeFqn})
                        MERGE (m)-[:RETURNS]->(t)
                        """).bindAll(Map.of("methodId", method.getId(),
                                            "typeFqn", method.getReturnTypeFqn())).run();
                }
                for (JavaMethodNode.ParameterRef param : method.getParameters()) {
                    neo4jClient.query("""
                        MATCH (m:JavaMethod {id: $methodId})
                        MATCH (t:JavaClass {fullyQualifiedName: $typeFqn})
                        MERGE (m)-[:ACCEPTS {paramName: $paramName, position: $position}]->(t)
                        """).bindAll(Map.of(
                            "methodId", method.getId(),
                            "typeFqn", param.typeFqn(),
                            "paramName", param.paramName(),
                            "position", param.position())).run();
                }
                for (String exFqn : method.getExceptionFqns()) {
                    neo4jClient.query("""
                        MATCH (m:JavaMethod {id: $methodId})
                        MATCH (t:JavaClass {fullyQualifiedName: $typeFqn})
                        MERGE (m)-[:THROWS]->(t)
                        """).bindAll(Map.of("methodId", method.getId(), "typeFqn", exFqn)).run();
                }
            }

            for (JavaFieldNode field : cls.getFields()) {
                if (field.getTypeFqn() != null) {
                    neo4jClient.query("""
                        MATCH (f:JavaField {id: $fieldId})
                        MATCH (t:JavaClass {fullyQualifiedName: $typeFqn})
                        MERGE (f)-[:USES_TYPE]->(t)
                        """).bindAll(Map.of("fieldId", field.getId(),
                                            "typeFqn", field.getTypeFqn())).run();
                }
            }
        }

        // Phase 5: CALLS relationships (best-effort)
        // Build lookup: classFqn -> (methodName -> List<methodId>)
        Map<String, Map<String, List<String>>> methodLookup = new HashMap<>();
        for (JavaClassNode cls : classIndex.values()) {
            Map<String, List<String>> byName = new HashMap<>();
            for (JavaMethodNode m : cls.getMethods()) {
                byName.computeIfAbsent(m.getName(), k -> new ArrayList<>()).add(m.getId());
            }
            methodLookup.put(cls.getFullyQualifiedName(), byName);
        }

        for (JavaClassNode cls : classIndex.values()) {
            for (JavaMethodNode method : cls.getMethods()) {
                for (JavaMethodNode.MethodCall call : method.getCalls()) {
                    String targetClassFqn = "this".equals(call.targetClassFqn())
                        ? cls.getFullyQualifiedName()
                        : call.targetClassFqn();
                    if (targetClassFqn == null) continue;

                    Map<String, List<String>> targetMethods = methodLookup.get(targetClassFqn);
                    if (targetMethods == null) continue;

                    List<String> targetIds = targetMethods.get(call.methodName());
                    if (targetIds == null || targetIds.isEmpty()) continue;

                    for (String targetId : targetIds) {
                        neo4jClient.query("""
                            MATCH (caller:JavaMethod {id: $callerId})
                            MATCH (callee:JavaMethod {id: $calleeId})
                            MERGE (caller)-[:CALLS]->(callee)
                            """).bindAll(Map.of("callerId", method.getId(),
                                                "calleeId", targetId)).run();
                    }
                }
            }
        }
    }

    static List<Path> detectSourceRoots(String rootPath) {
        Path root = Paths.get(rootPath);
        List<Path> candidates = List.of(
            root.resolve("src/main/java"),
            root.resolve("src/test/java"),
            root
        );
        return candidates.stream().filter(p -> Files.isDirectory(p)).toList();
    }

    static List<Path> detectClassDirectories(String rootPath) {
        Path root = Paths.get(rootPath);
        List<Path> candidates = List.of(
            root.resolve("build/classes/java/main"),
            root.resolve("build/classes/java/test"),
            root.resolve("target/classes"),
            root.resolve("target/test-classes"),
            root.resolve("out/production/classes")
        );
        return candidates.stream().filter(p -> Files.isDirectory(p)).toList();
    }

    static TypeSolver buildTypeSolver(List<Path> sourceRoots, List<Path> classDirs,
                                      ClassLoader parentLoader) {
        CombinedTypeSolver solver = new CombinedTypeSolver();
        solver.add(new ReflectionTypeSolver(false));
        for (Path sourceRoot : sourceRoots) {
            solver.add(new JavaParserTypeSolver(sourceRoot));
        }
        for (Path classDir : classDirs) {
            try {
                URL url = classDir.toUri().toURL();
                URLClassLoader loader = new URLClassLoader(new URL[]{url}, parentLoader);
                solver.add(new ClassLoaderTypeSolver(loader));
            } catch (Exception e) {
                log.warn("Could not add class directory {}: {}", classDir, e.getMessage());
            }
        }
        return solver;
    }
}
