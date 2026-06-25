package com.oshapovalov.openknowledgebase.service;

import com.oshapovalov.openknowledgebase.model.JavaClassNode;
import com.oshapovalov.openknowledgebase.model.JavaFieldNode;
import com.oshapovalov.openknowledgebase.model.JavaMethodNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;

class SyntheticMethodEnricherTest {

    private SyntheticMethodEnricher enricher;

    @BeforeEach
    void setUp() { enricher = new SyntheticMethodEnricher(); }

    @Test
    void enrich_atData_generatesGetterSetterEqualsHashCodeToStringConstructor() {
        JavaClassNode cls = cls("com.example.User", "lombok.Data");
        cls.getFields().add(field(cls.getFullyQualifiedName(), "name", "String", "java.lang.String", "private"));
        cls.getFields().add(field(cls.getFullyQualifiedName(), "age", "int", null, "private"));

        enricher.enrich(cls);

        List<String> names = methodNames(cls);
        assertThat(names).contains("getName", "getAge", "setName", "setAge",
            "toString", "equals", "hashCode", "canEqual", "User");
        // All generated methods are marked synthetic
        assertThat(cls.getMethods())
            .filteredOn(m -> m.getName().equals("getName"))
            .singleElement()
            .satisfies(m -> {
                assertThat(m.isSynthetic()).isTrue();
                assertThat(m.getGeneratedBy()).isEqualTo("lombok:@Data");
            });
    }

    @Test
    void enrich_atGetter_booleanField_generatesIsPrefix() {
        JavaClassNode cls = cls("com.example.Dto", "lombok.Getter");
        cls.getFields().add(field(cls.getFullyQualifiedName(), "active", "boolean", null, "private"));

        enricher.enrich(cls);

        assertThat(methodNames(cls)).contains("isActive");
        assertThat(methodNames(cls)).doesNotContain("getActive");
    }

    @Test
    void enrich_atGetter_nonBooleanField_generatesGetPrefix() {
        JavaClassNode cls = cls("com.example.Dto", "lombok.Getter");
        cls.getFields().add(field(cls.getFullyQualifiedName(), "count", "int", null, "private"));

        enricher.enrich(cls);

        assertThat(methodNames(cls)).contains("getCount");
    }

    @Test
    void enrich_atData_doesNotDuplicateExistingMethods() {
        JavaClassNode cls = cls("com.example.User", "lombok.Data");
        cls.getFields().add(field(cls.getFullyQualifiedName(), "name", "String", "java.lang.String", "private"));
        // Pre-existing real toString()
        JavaMethodNode existing = new JavaMethodNode();
        existing.setName("toString");
        existing.setSignature("toString()");
        existing.setId(JavaMethodNode.buildId("com.example.User", "toString()"));
        existing.setSynthetic(false);
        cls.getMethods().add(existing);

        enricher.enrich(cls);

        long toStringCount = cls.getMethods().stream()
            .filter(m -> m.getName().equals("toString")).count();
        assertThat(toStringCount).isEqualTo(1);
        assertThat(cls.getMethods()).filteredOn(m -> m.getName().equals("toString"))
            .singleElement().satisfies(m -> assertThat(m.isSynthetic()).isFalse());
    }

    @Test
    void enrich_atBuilder_generatesBuilderMethod() {
        JavaClassNode cls = cls("com.example.Order", "lombok.Builder");

        enricher.enrich(cls);

        assertThat(methodNames(cls)).contains("builder");
        assertThat(cls.getMethods()).filteredOn(m -> m.getName().equals("builder"))
            .singleElement().satisfies(m -> {
                assertThat(m.getModifiers()).contains("static");
                assertThat(m.getGeneratedBy()).isEqualTo("lombok:@Builder");
            });
    }

    @Test
    void enrich_atValue_generatesGettersAndEqualsButNoSetters() {
        JavaClassNode cls = cls("com.example.Point", "lombok.Value");
        cls.getFields().add(field(cls.getFullyQualifiedName(), "x", "int", null, "private final"));

        enricher.enrich(cls);

        assertThat(methodNames(cls)).contains("getX", "toString", "equals", "hashCode", "Point");
        assertThat(methodNames(cls)).doesNotContain("setX");
    }

    @Test
    void enrich_atNoArgsConstructor_generatesNoArgCtor() {
        JavaClassNode cls = cls("com.example.Config", "lombok.NoArgsConstructor");

        enricher.enrich(cls);

        assertThat(cls.getMethods())
            .anyMatch(m -> m.getName().equals("Config") && m.getSignature().equals("Config()"));
    }

    @Test
    void enrich_atAllArgsConstructor_generatesCtorWithAllFields() {
        JavaClassNode cls = cls("com.example.Pair", "lombok.AllArgsConstructor");
        cls.getFields().add(field(cls.getFullyQualifiedName(), "left", "String", "java.lang.String", "private"));
        cls.getFields().add(field(cls.getFullyQualifiedName(), "right", "String", "java.lang.String", "private"));

        enricher.enrich(cls);

        assertThat(cls.getMethods())
            .anyMatch(m -> m.getName().equals("Pair") && m.getSignature().equals("Pair(String,String)"));
    }

    @Test
    void enrich_fieldLevelGetter_generatesGetterOnlyForAnnotatedField() {
        JavaClassNode cls = cls("com.example.Mixed");
        JavaFieldNode annotated = field(cls.getFullyQualifiedName(), "email", "String", "java.lang.String", "private");
        annotated.getAnnotationFqns().add("lombok.Getter");
        JavaFieldNode plain = field(cls.getFullyQualifiedName(), "secret", "String", "java.lang.String", "private");
        cls.getFields().add(annotated);
        cls.getFields().add(plain);

        enricher.enrich(cls);

        assertThat(methodNames(cls)).contains("getEmail");
        assertThat(methodNames(cls)).doesNotContain("getSecret");
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private JavaClassNode cls(String fqn, String... annotFqns) {
        JavaClassNode c = new JavaClassNode();
        c.setFullyQualifiedName(fqn);
        c.setSimpleName(fqn.substring(fqn.lastIndexOf('.') + 1));
        c.setAnnotationFqns(new ArrayList<>(List.of(annotFqns)));
        return c;
    }

    private JavaFieldNode field(String classFqn, String name, String rawType, String typeFqn, String modifiers) {
        JavaFieldNode f = new JavaFieldNode();
        f.setName(name);
        f.setId(JavaFieldNode.buildId(classFqn, name));
        f.setRawTypeName(rawType);
        f.setTypeFqn(typeFqn);
        f.setModifiers(modifiers);
        f.setAnnotationFqns(new ArrayList<>());
        return f;
    }

    private List<String> methodNames(JavaClassNode cls) {
        return cls.getMethods().stream().map(JavaMethodNode::getName).toList();
    }
}
