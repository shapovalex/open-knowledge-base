package com.oshapovalov.openknowledgebase.model;

import lombok.Data;
import java.util.ArrayList;
import java.util.List;

@Data
public class JavaFieldNode {
    private String id;            // classFqn#fieldName
    private String name;
    private String typeFqn;       // null if unresolvable
    private String modifiers;
    private String declaringClassFqn;
    private List<String> annotationFqns = new ArrayList<>();

    public static String buildId(String classFqn, String fieldName) {
        return classFqn + "#" + fieldName;
    }
}
