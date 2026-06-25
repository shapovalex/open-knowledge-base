package com.oshapovalov.openknowledgebase.service;

import com.oshapovalov.openknowledgebase.model.JavaClassNode;
import com.oshapovalov.openknowledgebase.model.JavaFieldNode;
import com.oshapovalov.openknowledgebase.model.JavaMethodNode;
import org.springframework.stereotype.Service;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class SyntheticMethodEnricher {

    /**
     * Per-class enrichment: Lombok stubs, Spring Data stubs, MapStruct marking,
     * and proxy-behavior metadata. Call after parsing each class.
     */
    public void enrich(JavaClassNode cls) {
        enrichLombok(cls);
        enrichSpringData(cls);
        enrichMapStruct(cls);
        enrichProxyBehaviors(cls);
    }

    /**
     * Cross-class enrichment: Hibernate lazy-proxy field marking.
     * Requires the full class index — call once after all classes are parsed.
     */
    public void enrichHibernateFields(Collection<JavaClassNode> allClasses,
                                       Map<String, JavaClassNode> classIndex) {
        Set<String> entityFqns = allClasses.stream()
            .filter(cls -> hasAnnotation(cls.getAnnotationFqns(), "Entity"))
            .map(JavaClassNode::getFullyQualifiedName)
            .collect(Collectors.toSet());
        for (JavaClassNode cls : allClasses) {
            for (JavaFieldNode field : cls.getFields()) {
                if (field.getTypeFqn() != null && entityFqns.contains(field.getTypeFqn())) {
                    field.setLazyProxy(true);
                }
            }
        }
    }

    /**
     * Convenience: run per-class enrichment on all classes, then Hibernate pass.
     */
    public void enrichAll(Collection<JavaClassNode> classes) {
        classes.forEach(this::enrich);
        Map<String, JavaClassNode> index = classes.stream()
            .collect(Collectors.toMap(JavaClassNode::getFullyQualifiedName, c -> c, (a, b) -> a));
        enrichHibernateFields(classes, index);
    }

    // ── Lombok ────────────────────────────────────────────────────────────────

    private void enrichLombok(JavaClassNode cls) {
        List<String> ann = cls.getAnnotationFqns();

        if (hasAnnotation(ann, "lombok.Data")) {
            addGetters(cls, "lombok:@Data");
            addSetters(cls, "lombok:@Data");
            addToString(cls, "lombok:@Data");
            addEqualsHashCode(cls, "lombok:@Data");
            addRequiredArgsConstructor(cls, "lombok:@Data");
        }
        if (hasAnnotation(ann, "lombok.Value")) {
            addGetters(cls, "lombok:@Value");
            addToString(cls, "lombok:@Value");
            addEqualsHashCode(cls, "lombok:@Value");
            addAllArgsConstructor(cls, "lombok:@Value");
        }
        if (hasAnnotation(ann, "lombok.Getter")) {
            addGetters(cls, "lombok:@Getter");
        }
        if (hasAnnotation(ann, "lombok.Setter")) {
            addSetters(cls, "lombok:@Setter");
        }
        if (hasAnnotation(ann, "lombok.ToString")) {
            addToString(cls, "lombok:@ToString");
        }
        if (hasAnnotation(ann, "lombok.EqualsAndHashCode")) {
            addEqualsHashCode(cls, "lombok:@EqualsAndHashCode");
        }
        if (hasAnnotation(ann, "lombok.AllArgsConstructor")) {
            addAllArgsConstructor(cls, "lombok:@AllArgsConstructor");
        }
        if (hasAnnotation(ann, "lombok.NoArgsConstructor")) {
            addNoArgsConstructor(cls, "lombok:@NoArgsConstructor");
        }
        if (hasAnnotation(ann, "lombok.RequiredArgsConstructor")) {
            addRequiredArgsConstructor(cls, "lombok:@RequiredArgsConstructor");
        }
        if (hasAnnotation(ann, "lombok.Builder")) {
            addBuilderMethod(cls, "lombok:@Builder");
        }

        // Field-level @Getter / @Setter (only when class-level annotation is absent)
        boolean classGetter = hasAnnotation(ann, "lombok.Getter") || hasAnnotation(ann, "lombok.Data")
            || hasAnnotation(ann, "lombok.Value");
        boolean classSetter = hasAnnotation(ann, "lombok.Setter") || hasAnnotation(ann, "lombok.Data");
        for (JavaFieldNode field : cls.getFields()) {
            if (!classGetter && hasAnnotation(field.getAnnotationFqns(), "lombok.Getter")) {
                addGetterForField(cls, field, "lombok:@Getter");
            }
            if (!classSetter && hasAnnotation(field.getAnnotationFqns(), "lombok.Setter")) {
                addSetterForField(cls, field, "lombok:@Setter");
            }
        }
    }

    private void addGetters(JavaClassNode cls, String generatedBy) {
        for (JavaFieldNode field : cls.getFields()) {
            if (isStatic(field)) continue;
            addGetterForField(cls, field, generatedBy);
        }
    }

    private void addGetterForField(JavaClassNode cls, JavaFieldNode field, String generatedBy) {
        String name = isBoolean(field)
            ? "is" + capitalize(field.getName())
            : "get" + capitalize(field.getName());
        addIfAbsent(cls, syntheticMethod(cls.getFullyQualifiedName(), name, name + "()", "public", generatedBy));
    }

    private void addSetters(JavaClassNode cls, String generatedBy) {
        for (JavaFieldNode field : cls.getFields()) {
            if (isStatic(field) || isFinal(field)) continue;
            addSetterForField(cls, field, generatedBy);
        }
    }

    private void addSetterForField(JavaClassNode cls, JavaFieldNode field, String generatedBy) {
        String paramType = field.getRawTypeName() != null ? field.getRawTypeName() : "Object";
        String name = "set" + capitalize(field.getName());
        String sig = name + "(" + paramType + ")";
        addIfAbsent(cls, syntheticMethod(cls.getFullyQualifiedName(), name, sig, "public", generatedBy));
    }

    private void addToString(JavaClassNode cls, String generatedBy) {
        addIfAbsent(cls, syntheticMethod(cls.getFullyQualifiedName(), "toString", "toString()", "public", generatedBy));
    }

    private void addEqualsHashCode(JavaClassNode cls, String generatedBy) {
        addIfAbsent(cls, syntheticMethod(cls.getFullyQualifiedName(), "equals", "equals(Object)", "public", generatedBy));
        addIfAbsent(cls, syntheticMethod(cls.getFullyQualifiedName(), "hashCode", "hashCode()", "public", generatedBy));
        addIfAbsent(cls, syntheticMethod(cls.getFullyQualifiedName(), "canEqual", "canEqual(Object)", "public", generatedBy));
    }

    private void addAllArgsConstructor(JavaClassNode cls, String generatedBy) {
        String params = cls.getFields().stream()
            .map(f -> f.getRawTypeName() != null ? f.getRawTypeName() : "Object")
            .collect(Collectors.joining(","));
        String name = cls.getSimpleName();
        addIfAbsent(cls, syntheticMethod(cls.getFullyQualifiedName(), name, name + "(" + params + ")", "public", generatedBy));
    }

    private void addNoArgsConstructor(JavaClassNode cls, String generatedBy) {
        String name = cls.getSimpleName();
        addIfAbsent(cls, syntheticMethod(cls.getFullyQualifiedName(), name, name + "()", "public", generatedBy));
    }

    private void addRequiredArgsConstructor(JavaClassNode cls, String generatedBy) {
        String params = cls.getFields().stream()
            .filter(f -> isFinal(f) || hasAnnotation(f.getAnnotationFqns(), "NonNull")
                      || hasAnnotation(f.getAnnotationFqns(), "NotNull"))
            .map(f -> f.getRawTypeName() != null ? f.getRawTypeName() : "Object")
            .collect(Collectors.joining(","));
        String name = cls.getSimpleName();
        addIfAbsent(cls, syntheticMethod(cls.getFullyQualifiedName(), name, name + "(" + params + ")", "public", generatedBy));
    }

    private void addBuilderMethod(JavaClassNode cls, String generatedBy) {
        addIfAbsent(cls, syntheticMethod(cls.getFullyQualifiedName(), "builder", "builder()", "public static", generatedBy));
    }

    // ── Spring Data ───────────────────────────────────────────────────────────

    private static final List<String> REPOSITORY_FQNS = List.of(
        "org.springframework.data.repository.CrudRepository",
        "org.springframework.data.jpa.repository.JpaRepository",
        "org.springframework.data.repository.PagingAndSortingRepository"
    );

    private static final List<String> CRUD_METHOD_NAMES = List.of(
        "save", "saveAll", "findById", "existsById", "findAll",
        "findAllById", "count", "deleteById", "delete", "deleteAllById", "deleteAll"
    );

    private void enrichSpringData(JavaClassNode cls) {
        boolean isRepo = cls.getInterfaceFqns().stream()
            .anyMatch(fqn -> REPOSITORY_FQNS.contains(fqn));
        if (!isRepo) return;
        for (String methodName : CRUD_METHOD_NAMES) {
            addIfAbsent(cls, syntheticMethod(cls.getFullyQualifiedName(), methodName,
                methodName + "()", "public", "spring-data:CrudRepository"));
        }
    }

    // ── MapStruct ─────────────────────────────────────────────────────────────

    private void enrichMapStruct(JavaClassNode cls) {
        if (!hasAnnotation(cls.getAnnotationFqns(), "org.mapstruct.Mapper")) return;
        for (JavaMethodNode method : cls.getMethods()) {
            String mods = method.getModifiers();
            boolean isDefault = mods != null && mods.contains("default");
            if (!isDefault && !method.isSynthetic()) {
                method.setSynthetic(true);
                method.setGeneratedBy("mapstruct:@Mapper");
            }
        }
    }

    // ── Proxy metadata ────────────────────────────────────────────────────────

    private void enrichProxyBehaviors(JavaClassNode cls) {
        for (JavaMethodNode method : cls.getMethods()) {
            if (method.isSynthetic()) continue;
            List<String> behaviors = new ArrayList<>();
            List<String> ann = method.getAnnotationFqns();
            if (hasAnnotation(ann, "Transactional")) behaviors.add("TRANSACTIONAL");
            if (hasAnnotation(ann, "Cacheable"))     behaviors.add("CACHEABLE");
            if (hasAnnotation(ann, "CacheEvict"))    behaviors.add("CACHE_EVICT");
            if (hasAnnotation(ann, "CachePut"))      behaviors.add("CACHE_PUT");
            if (hasAnnotation(ann, "Async"))         behaviors.add("ASYNC");
            method.setProxyBehaviors(behaviors);
        }
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    private JavaMethodNode syntheticMethod(String classFqn, String name, String signature,
                                            String modifiers, String generatedBy) {
        JavaMethodNode m = new JavaMethodNode();
        m.setName(name);
        m.setSignature(signature);
        m.setId(JavaMethodNode.buildId(classFqn, signature));
        m.setDeclaringClassFqn(classFqn);
        m.setModifiers(modifiers);
        m.setSynthetic(true);
        m.setGeneratedBy(generatedBy);
        m.setSourceCode("");
        return m;
    }

    private void addIfAbsent(JavaClassNode cls, JavaMethodNode method) {
        boolean exists = cls.getMethods().stream()
            .anyMatch(m -> m.getSignature().equals(method.getSignature()));
        if (!exists) cls.getMethods().add(method);
    }

    /** Matches by exact FQN (e.g. "lombok.Data") or by simple-name suffix (e.g. "Transactional"). */
    private boolean hasAnnotation(List<String> fqns, String fqnOrSimpleName) {
        return fqns.stream().anyMatch(f ->
            f.equals(fqnOrSimpleName) || f.endsWith("." + fqnOrSimpleName));
    }

    private boolean isBoolean(JavaFieldNode field) {
        return "boolean".equals(field.getRawTypeName())
            || "Boolean".equals(field.getRawTypeName())
            || "java.lang.Boolean".equals(field.getTypeFqn());
    }

    private boolean isStatic(JavaFieldNode field) {
        return field.getModifiers() != null && field.getModifiers().contains("static");
    }

    private boolean isFinal(JavaFieldNode field) {
        return field.getModifiers() != null && field.getModifiers().contains("final");
    }

    private static String capitalize(String s) {
        if (s == null || s.isEmpty()) return s;
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }
}
