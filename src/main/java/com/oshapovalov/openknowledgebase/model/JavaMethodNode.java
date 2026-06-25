package com.oshapovalov.openknowledgebase.model;

import lombok.Data;
import java.util.ArrayList;
import java.util.List;

@Data
public class JavaMethodNode {
    private String id;            // classFqn#signature
    private String name;
    private String signature;     // name(ParamType1,ParamType2)
    private String modifiers;     // space-separated, e.g. "public static"
    private String sourceCode;
    private String declaringClassFqn;

    private String returnTypeFqn;             // null for void or unresolvable
    private List<ParameterRef> parameters = new ArrayList<>();
    private List<String> exceptionFqns = new ArrayList<>();
    private List<String> annotationFqns = new ArrayList<>();
    private List<MethodCall> calls = new ArrayList<>();

    public record ParameterRef(String typeFqn, String paramName, int position) {}

    // targetClassFqn: Symbol Solver-confirmed FQN of the declaring type,
    //                 or heuristic best-effort on fallback; "this" for same-class calls
    public record MethodCall(String targetClassFqn, String methodName) {}

    public static String buildId(String classFqn, String signature) {
        return classFqn + "#" + signature;
    }
}
