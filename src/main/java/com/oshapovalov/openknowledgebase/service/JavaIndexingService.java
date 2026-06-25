package com.oshapovalov.openknowledgebase.service;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.resolution.TypeSolver;
import com.github.javaparser.symbolsolver.JavaSymbolSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.*;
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
    private final SyntheticMethodEnricher syntheticMethodEnricher;
    private final Neo4jClient neo4jClient;

    public JavaIndexingService(TaskRegistry taskRegistry,
                                JavaParserService javaParserService,
                                SyntheticMethodEnricher syntheticMethodEnricher,
                                Neo4jClient neo4jClient) {
        this.taskRegistry = taskRegistry;
        this.javaParserService = javaParserService;
        this.syntheticMethodEnricher = syntheticMethodEnricher;
        this.neo4jClient = neo4jClient;
    }

    @Async("taskExecutor")
    public void indexAsync(String taskId, String path, List<String> classpathJars, String database) {
        taskRegistry.updateStatus(taskId, TaskStatusEnum.RUNNING);
        try {
            List<File> javaFiles = collectJavaFiles(path);
            taskRegistry.setFilesFound(taskId, javaFiles.size());
            log.info("[task={}] Found {} Java files in {}", taskId, javaFiles.size(), path);

            List<Path> sourceRoots = detectSourceRoots(path);
            List<Path> classDirs   = detectClassDirectories(path);
            List<Path> jarFiles    = detectJarFiles(path, classpathJars);
            log.info("[task={}] TypeSolver: {} source roots, {} class dirs, {} jars",
                taskId, sourceRoots.size(), classDirs.size(), jarFiles.size());
            TypeSolver typeSolver  = buildTypeSolver(sourceRoots, classDirs, jarFiles, getClass().getClassLoader());
            ParserConfiguration parserConfig = new ParserConfiguration()
                .setSymbolResolver(new JavaSymbolSolver(typeSolver));
            JavaParser parser = new JavaParser(parserConfig);

            Map<String, JavaClassNode> classIndex = new LinkedHashMap<>();
            int total = javaFiles.size();
            for (int i = 0; i < total; i++) {
                File file = javaFiles.get(i);
                log.info("[task={}] Parsing [{}/{}] {}", taskId, i + 1, total, file.getName());
                try {
                    List<JavaClassNode> parsed = javaParserService.parseFile(file, parser);
                    for (JavaClassNode cls : parsed) {
                        classIndex.put(cls.getFullyQualifiedName(), cls);
                    }
                    taskRegistry.incrementFilesProcessed(taskId);
                } catch (Throwable e) {
                    log.warn("[task={}] Failed to parse {} ({}): {}", taskId, file.getName(), e.getClass().getSimpleName(), e.getMessage());
                    taskRegistry.addError(taskId, file.getName(), e.getClass().getSimpleName() + ": " + e.getMessage());
                }
            }

            log.info("[task={}] Parsing complete: {} classes from {} files ({} errors)",
                taskId, classIndex.size(), total,
                taskRegistry.getTask(taskId).map(t -> t.errors().size()).orElse(0));

            log.info("[task={}] Starting enrichment for {} classes", taskId, classIndex.size());
            long enrichStart = System.currentTimeMillis();
            syntheticMethodEnricher.enrichAll(classIndex.values());
            log.info("[task={}] Enrichment done in {}ms. Writing to Neo4j database '{}'",
                taskId, System.currentTimeMillis() - enrichStart, database);

            writeToNeo4j(classIndex, database, taskId);

            TaskStatusEnum finalStatus = classIndex.isEmpty() && !javaFiles.isEmpty()
                ? TaskStatusEnum.FAILED : TaskStatusEnum.COMPLETED;
            taskRegistry.updateStatus(taskId, finalStatus);

        } catch (Throwable e) {
            log.error("[task={}] Indexing failed: {}", taskId, e.getMessage(), e);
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

    private void writeToNeo4j(Map<String, JavaClassNode> classIndex, String database, String taskId) {
        long t0 = System.currentTimeMillis();
        log.info("[task={}][Neo4j] Starting write: {} classes to database '{}'", taskId, classIndex.size(), database);

        // Collect all referenced FQNs for stub nodes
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
                allReferencedFqns.addAll(m.getInstantiates());
            }
            for (JavaFieldNode f : cls.getFields()) {
                if (f.getTypeFqn() != null) allReferencedFqns.add(f.getTypeFqn());
                allReferencedFqns.addAll(f.getAnnotationFqns());
            }
        }

        // Phase 1: merge JavaClass nodes (resolved + stubs)
        log.info("[task={}][Neo4j] Phase 1: merging class nodes ({} resolved + {} stubs)",
            taskId, classIndex.size(), allReferencedFqns.stream().filter(fqn -> !classIndex.containsKey(fqn)).count());
        long t1 = System.currentTimeMillis();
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
                """).in(database).bindAll(Map.of("classes", classRows)).run();
        }

        log.info("[task={}][Neo4j] Phase 1 done in {}ms", taskId, System.currentTimeMillis() - t1);

        // Phase 2: JavaPackage nodes + IN_PACKAGE
        long t2 = System.currentTimeMillis();
        Set<String> packages = new HashSet<>();
        classIndex.values().stream()
            .map(c -> { String fqn = c.getFullyQualifiedName(); int dot = fqn.lastIndexOf('.'); return dot > 0 ? fqn.substring(0, dot) : null; })
            .filter(Objects::nonNull)
            .forEach(packages::add);
        if (!packages.isEmpty()) {
            neo4jClient.query("UNWIND $names AS name MERGE (:JavaPackage {name: name})")
                .in(database).bindAll(Map.of("names", packages.stream().toList())).run();
            for (JavaClassNode cls : classIndex.values()) {
                String fqn = cls.getFullyQualifiedName();
                int dot = fqn.lastIndexOf('.');
                if (dot > 0) {
                    neo4jClient.query("""
                        MATCH (c:JavaClass {fullyQualifiedName: $fqn})
                        MATCH (p:JavaPackage {name: $pkg})
                        MERGE (c)-[:IN_PACKAGE]->(p)
                        """).in(database).bindAll(Map.of("fqn", fqn, "pkg", fqn.substring(0, dot))).run();
                }
            }
        }

        log.info("[task={}][Neo4j] Phase 2 done in {}ms ({} packages)", taskId, System.currentTimeMillis() - t2, packages.size());

        // Phase 3: JavaMethod + JavaField nodes + HAS_METHOD, HAS_FIELD
        long t3 = System.currentTimeMillis();
        log.info("[task={}][Neo4j] Phase 3: writing method/field nodes for {} classes", taskId, classIndex.size());
        for (JavaClassNode cls : classIndex.values()) {
            if (!cls.getMethods().isEmpty()) {
                List<Map<String, Object>> methodRows = cls.getMethods().stream()
                    .map(m -> {
                        Map<String, Object> row = new HashMap<>();
                        row.put("id", m.getId());
                        row.put("name", m.getName());
                        row.put("signature", m.getSignature());
                        row.put("modifiers", Objects.requireNonNullElse(m.getModifiers(), ""));
                        row.put("sourceCode", Objects.requireNonNullElse(m.getSourceCode(), ""));
                        row.put("synthetic", m.isSynthetic());
                        row.put("generatedBy", Objects.requireNonNullElse(m.getGeneratedBy(), ""));
                        row.put("proxyBehaviors", m.getProxyBehaviors());
                        return row;
                    }).toList();
                neo4jClient.query("""
                    UNWIND $methods AS m
                    MERGE (n:JavaMethod {id: m.id})
                    SET n.name = m.name, n.signature = m.signature,
                        n.modifiers = m.modifiers, n.sourceCode = m.sourceCode,
                        n.synthetic = m.synthetic, n.generatedBy = m.generatedBy,
                        n.proxyBehaviors = m.proxyBehaviors
                    """).in(database).bindAll(Map.of("methods", methodRows)).run();

                List<String> methodIds = cls.getMethods().stream().map(JavaMethodNode::getId).toList();
                neo4jClient.query("""
                    MATCH (c:JavaClass {fullyQualifiedName: $classFqn})
                    UNWIND $ids AS id
                    MATCH (m:JavaMethod {id: id})
                    MERGE (c)-[:HAS_METHOD]->(m)
                    """).in(database).bindAll(Map.of("classFqn", cls.getFullyQualifiedName(), "ids", methodIds)).run();
            }

            if (!cls.getFields().isEmpty()) {
                List<Map<String, Object>> fieldRows = cls.getFields().stream()
                    .map(f -> {
                        Map<String, Object> row = new HashMap<>();
                        row.put("id", f.getId());
                        row.put("name", f.getName());
                        row.put("typeFqn", Objects.requireNonNullElse(f.getTypeFqn(), ""));
                        row.put("modifiers", Objects.requireNonNullElse(f.getModifiers(), ""));
                        row.put("lazyProxy", f.isLazyProxy());
                        return row;
                    }).toList();
                neo4jClient.query("""
                    UNWIND $fields AS f
                    MERGE (n:JavaField {id: f.id})
                    SET n.name = f.name, n.typeFqn = f.typeFqn, n.modifiers = f.modifiers,
                        n.lazyProxy = f.lazyProxy
                    """).in(database).bindAll(Map.of("fields", fieldRows)).run();

                List<String> fieldIds = cls.getFields().stream().map(JavaFieldNode::getId).toList();
                neo4jClient.query("""
                    MATCH (c:JavaClass {fullyQualifiedName: $classFqn})
                    UNWIND $ids AS id
                    MATCH (f:JavaField {id: id})
                    MERGE (c)-[:HAS_FIELD]->(f)
                    """).in(database).bindAll(Map.of("classFqn", cls.getFullyQualifiedName(), "ids", fieldIds)).run();
            }
        }

        log.info("[task={}][Neo4j] Phase 3 done in {}ms", taskId, System.currentTimeMillis() - t3);

        // Phase 4: cross-class relationships
        long t4 = System.currentTimeMillis();
        log.info("[task={}][Neo4j] Phase 4: writing cross-class relationships for {} classes", taskId, classIndex.size());
        for (JavaClassNode cls : classIndex.values()) {
            String classFqn = cls.getFullyQualifiedName();

            if (cls.getSuperClassFqn() != null) {
                neo4jClient.query("""
                    MATCH (c:JavaClass {fullyQualifiedName: $from})
                    MATCH (s:JavaClass {fullyQualifiedName: $to})
                    MERGE (c)-[:EXTENDS]->(s)
                    """).in(database).bindAll(Map.of("from", classFqn, "to", cls.getSuperClassFqn())).run();
            }

            for (String ifaceFqn : cls.getInterfaceFqns()) {
                neo4jClient.query("""
                    MATCH (c:JavaClass {fullyQualifiedName: $from})
                    MATCH (i:JavaClass {fullyQualifiedName: $to})
                    MERGE (c)-[:IMPLEMENTS]->(i)
                    """).in(database).bindAll(Map.of("from", classFqn, "to", ifaceFqn)).run();
            }

            for (String annotFqn : cls.getAnnotationFqns()) {
                neo4jClient.query("""
                    MATCH (c:JavaClass {fullyQualifiedName: $from})
                    MATCH (a:JavaClass {fullyQualifiedName: $to})
                    MERGE (c)-[:ANNOTATED_WITH]->(a)
                    """).in(database).bindAll(Map.of("from", classFqn, "to", annotFqn)).run();
            }

            for (JavaMethodNode method : cls.getMethods()) {
                for (String annotFqn : method.getAnnotationFqns()) {
                    neo4jClient.query("""
                        MATCH (m:JavaMethod {id: $methodId})
                        MATCH (a:JavaClass {fullyQualifiedName: $to})
                        MERGE (m)-[:ANNOTATED_WITH]->(a)
                        """).in(database).bindAll(Map.of("methodId", method.getId(), "to", annotFqn)).run();
                }
            }

            for (JavaFieldNode field : cls.getFields()) {
                for (String annotFqn : field.getAnnotationFqns()) {
                    neo4jClient.query("""
                        MATCH (f:JavaField {id: $fieldId})
                        MATCH (a:JavaClass {fullyQualifiedName: $to})
                        MERGE (f)-[:ANNOTATED_WITH]->(a)
                        """).in(database).bindAll(Map.of("fieldId", field.getId(), "to", annotFqn)).run();
                }
            }

            for (JavaMethodNode method : cls.getMethods()) {
                if (method.getReturnTypeFqn() != null) {
                    neo4jClient.query("""
                        MATCH (m:JavaMethod {id: $methodId})
                        MATCH (t:JavaClass {fullyQualifiedName: $typeFqn})
                        MERGE (m)-[:RETURNS]->(t)
                        """).in(database).bindAll(Map.of("methodId", method.getId(),
                                                          "typeFqn", method.getReturnTypeFqn())).run();
                }
                for (JavaMethodNode.ParameterRef param : method.getParameters()) {
                    neo4jClient.query("""
                        MATCH (m:JavaMethod {id: $methodId})
                        MATCH (t:JavaClass {fullyQualifiedName: $typeFqn})
                        MERGE (m)-[:ACCEPTS {paramName: $paramName, position: $position}]->(t)
                        """).in(database).bindAll(Map.of(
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
                        """).in(database).bindAll(Map.of("methodId", method.getId(), "typeFqn", exFqn)).run();
                }
            }

            for (JavaFieldNode field : cls.getFields()) {
                if (field.getTypeFqn() != null) {
                    neo4jClient.query("""
                        MATCH (f:JavaField {id: $fieldId})
                        MATCH (t:JavaClass {fullyQualifiedName: $typeFqn})
                        MERGE (f)-[:USES_TYPE]->(t)
                        """).in(database).bindAll(Map.of("fieldId", field.getId(),
                                                          "typeFqn", field.getTypeFqn())).run();
                }
            }
        }

        log.info("[task={}][Neo4j] Phase 4 done in {}ms", taskId, System.currentTimeMillis() - t4);

        // Phase 5: CALLS relationships (best-effort)
        long t5 = System.currentTimeMillis();
        log.info("[task={}][Neo4j] Phase 5: writing CALLS relationships", taskId);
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
                            """).in(database).bindAll(Map.of("callerId", method.getId(),
                                                              "calleeId", targetId)).run();
                    }
                }
            }
        }

        log.info("[task={}][Neo4j] Phase 5 done in {}ms", taskId, System.currentTimeMillis() - t5);

        // Phase 6: INSTANTIATES relationships
        long t6 = System.currentTimeMillis();
        log.info("[task={}][Neo4j] Phase 6: writing INSTANTIATES relationships", taskId);
        for (JavaClassNode cls : classIndex.values()) {
            for (JavaMethodNode method : cls.getMethods()) {
                for (String targetFqn : method.getInstantiates()) {
                    neo4jClient.query("""
                        MATCH (m:JavaMethod {id: $methodId})
                        MATCH (t:JavaClass {fullyQualifiedName: $typeFqn})
                        MERGE (m)-[:INSTANTIATES]->(t)
                        """).in(database).bindAll(Map.of("methodId", method.getId(),
                                                          "typeFqn", targetFqn)).run();
                }
            }
        }
        log.info("[task={}][Neo4j] Phase 6 done in {}ms. Total write: {}ms",
            taskId, System.currentTimeMillis() - t6, System.currentTimeMillis() - t0);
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

    static List<Path> detectJarFiles(String rootPath, List<String> extraPaths) {
        List<Path> result = new ArrayList<>();
        Path root = Paths.get(rootPath);

        for (String subdir : List.of("lib", "libs", "build/libs")) {
            Path dir = root.resolve(subdir);
            if (Files.isDirectory(dir)) {
                try (Stream<Path> walk = Files.walk(dir)) {
                    walk.filter(p -> p.toString().endsWith(".jar")).forEach(result::add);
                } catch (Exception e) {
                    log.warn("Could not scan JAR directory {}: {}", dir, e.getMessage());
                }
            }
        }

        for (String extra : extraPaths) {
            Path p = Paths.get(extra);
            if (Files.isRegularFile(p) && p.toString().endsWith(".jar")) {
                result.add(p);
            } else if (Files.isDirectory(p)) {
                try (Stream<Path> walk = Files.walk(p)) {
                    walk.filter(f -> f.toString().endsWith(".jar")).forEach(result::add);
                } catch (Exception e) {
                    log.warn("Could not scan extra JAR directory {}: {}", p, e.getMessage());
                }
            }
        }

        return result;
    }

    static TypeSolver buildTypeSolver(List<Path> sourceRoots, List<Path> classDirs,
                                       List<Path> jarFiles, ClassLoader parentLoader) {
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
        for (Path jar : jarFiles) {
            try {
                solver.add(new JarTypeSolver(jar));
            } catch (Exception e) {
                log.warn("Could not add JAR {}: {}", jar, e.getMessage());
            }
        }
        return solver;
    }
}
