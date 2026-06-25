package com.oshapovalov.openknowledgebase.model;

import lombok.Data;
import java.util.ArrayList;
import java.util.List;

@Data
public class JavaFieldNode {
    private String id;
    private String name;
    private String typeFqn;
    private String modifiers;
    private String declaringClassFqn;
    private List<String> annotationFqns = new ArrayList<>();

    // Feature 1: raw type name for setter signatures and boolean detection
    private String rawTypeName;
    // Feature 1: Hibernate lazy proxy marker
    private boolean lazyProxy = false;

    public static String buildId(String classFqn, String fieldName) {
        return classFqn + "#" + fieldName;
    }
}
