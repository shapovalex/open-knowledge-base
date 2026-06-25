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
    private List<UnresolvedCall> unresolvedCalls = new ArrayList<>();

    public record ParameterRef(String typeFqn, String paramName, int position) {}

    // scopeTypeFqn: resolved FQN of the object the method is called on,
    //               "this" for same-class calls, null if unresolvable
    public record UnresolvedCall(String scopeTypeFqn, String methodName) {}

    public static String buildId(String classFqn, String signature) {
        return classFqn + "#" + signature;
    }
}
