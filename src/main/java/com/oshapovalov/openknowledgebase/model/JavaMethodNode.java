package com.oshapovalov.openknowledgebase.model;

import lombok.Data;
import java.util.ArrayList;
import java.util.List;

@Data
public class JavaMethodNode {
    private String id;
    private String name;
    private String signature;
    private String modifiers;
    private String sourceCode;
    private String declaringClassFqn;

    private String returnTypeFqn;
    private List<ParameterRef> parameters = new ArrayList<>();
    private List<String> exceptionFqns = new ArrayList<>();
    private List<String> annotationFqns = new ArrayList<>();
    private List<MethodCall> calls = new ArrayList<>();

    // Feature 1: synthetic method enrichment
    private boolean synthetic = false;
    private String generatedBy;
    private List<String> proxyBehaviors = new ArrayList<>();

    // Feature 2: INSTANTIATES edges
    private List<String> instantiates = new ArrayList<>();

    public record ParameterRef(String typeFqn, String paramName, int position) {}

    public record MethodCall(String targetClassFqn, String methodName) {}

    public static String buildId(String classFqn, String signature) {
        return classFqn + "#" + signature;
    }
}
