package com.oshapovalov.openknowledgebase.model;

import lombok.Data;
import java.util.ArrayList;
import java.util.List;

@Data
public class JavaClassNode {
    private String fullyQualifiedName;
    private String simpleName;
    private JavaClassKind kind;
    private String sourceCode;
    private String filePath;
    private boolean resolved = true;

    // cross-class reference FQNs (resolved best-effort from imports)
    private String superClassFqn;
    private List<String> interfaceFqns = new ArrayList<>();
    private List<String> annotationFqns = new ArrayList<>();

    // owned nodes
    private List<JavaMethodNode> methods = new ArrayList<>();
    private List<JavaFieldNode> fields = new ArrayList<>();
}
