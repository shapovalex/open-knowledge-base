package com.oshapovalov.openknowledgebase.service;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.ImportDeclaration;
import com.github.javaparser.ast.body.*;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.MethodReferenceExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.ast.expr.TypeExpr;
import com.github.javaparser.ast.type.Type;
import com.github.javaparser.resolution.declarations.ResolvedConstructorDeclaration;
import com.github.javaparser.resolution.UnsolvedSymbolException;
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration;
import com.oshapovalov.openknowledgebase.model.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import java.io.File;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class JavaParserService {

    private static final Logger log = LoggerFactory.getLogger(JavaParserService.class);

    private static final Set<String> JAVA_LANG = Set.of(
        "String", "Integer", "Long", "Boolean", "Object", "Number", "Byte",
        "Short", "Character", "Float", "Double", "Void", "Exception",
        "RuntimeException", "Throwable", "Error", "IllegalArgumentException",
        "IllegalStateException", "NullPointerException",
        "UnsupportedOperationException", "IndexOutOfBoundsException",
        "StringBuilder", "StringBuffer", "Comparable", "Iterable",
        "Runnable", "Thread", "System", "Math", "Override", "Deprecated",
        "SuppressWarnings", "FunctionalInterface"
    );

    public List<JavaClassNode> parseFile(File file, JavaParser parser) throws Exception {
        ParseResult<CompilationUnit> parseResult = parser.parse(file);
        CompilationUnit cu = parseResult.getResult()
            .orElseThrow(() -> new IllegalArgumentException("Failed to parse " + file.getName()));
        String packageName = cu.getPackageDeclaration()
            .map(pd -> pd.getNameAsString()).orElse("");
        Map<String, String> importMap = buildImportMap(cu);

        List<JavaClassNode> result = new ArrayList<>();
        cu.findAll(ClassOrInterfaceDeclaration.class)
            .forEach(decl -> result.add(parseClassOrInterface(decl, packageName, importMap, file)));
        cu.findAll(EnumDeclaration.class)
            .forEach(decl -> result.add(parseEnum(decl, packageName, importMap, file)));
        cu.findAll(AnnotationDeclaration.class)
            .forEach(decl -> result.add(parseAnnotation(decl, packageName, importMap, file)));
        return result;
    }

    private JavaClassNode parseClassOrInterface(ClassOrInterfaceDeclaration decl,
            String packageName, Map<String, String> importMap, File file) {
        JavaClassNode node = new JavaClassNode();
        String simpleName = decl.getNameAsString();
        String fqn = fqn(packageName, simpleName);
        node.setFullyQualifiedName(fqn);
        node.setSimpleName(simpleName);
        node.setKind(decl.isInterface() ? JavaClassKind.INTERFACE : JavaClassKind.CLASS);
        node.setSourceCode(decl.toString());
        node.setFilePath(file.getAbsolutePath());

        if (decl.isInterface()) {
            decl.getExtendedTypes().forEach(t ->
                node.getInterfaceFqns().add(resolveType(t.getNameAsString(), importMap, packageName)));
        } else {
            decl.getExtendedTypes().stream().findFirst().ifPresent(t ->
                node.setSuperClassFqn(resolveType(t.getNameAsString(), importMap, packageName)));
        }
        decl.getImplementedTypes().forEach(t ->
            node.getInterfaceFqns().add(resolveType(t.getNameAsString(), importMap, packageName)));
        decl.getAnnotations().forEach(a ->
            node.getAnnotationFqns().add(resolveType(a.getNameAsString(), importMap, packageName)));

        decl.getMethods().forEach(m ->
            node.getMethods().add(parseMethod(m, fqn, importMap, packageName)));
        decl.getFields().forEach(f ->
            parseFields(f, fqn, importMap, packageName).forEach(node.getFields()::add));
        return node;
    }

    private JavaClassNode parseEnum(EnumDeclaration decl, String packageName,
            Map<String, String> importMap, File file) {
        JavaClassNode node = new JavaClassNode();
        String simpleName = decl.getNameAsString();
        String fqn = fqn(packageName, simpleName);
        node.setFullyQualifiedName(fqn);
        node.setSimpleName(simpleName);
        node.setKind(JavaClassKind.ENUM);
        node.setSourceCode(decl.toString());
        node.setFilePath(file.getAbsolutePath());
        decl.getImplementedTypes().forEach(t ->
            node.getInterfaceFqns().add(resolveType(t.getNameAsString(), importMap, packageName)));
        decl.getMethods().forEach(m ->
            node.getMethods().add(parseMethod(m, fqn, importMap, packageName)));
        return node;
    }

    private JavaClassNode parseAnnotation(AnnotationDeclaration decl, String packageName,
            Map<String, String> importMap, File file) {
        JavaClassNode node = new JavaClassNode();
        String simpleName = decl.getNameAsString();
        node.setFullyQualifiedName(fqn(packageName, simpleName));
        node.setSimpleName(simpleName);
        node.setKind(JavaClassKind.ANNOTATION);
        node.setSourceCode(decl.toString());
        node.setFilePath(file.getAbsolutePath());
        return node;
    }

    private JavaMethodNode parseMethod(MethodDeclaration decl, String classFqn,
            Map<String, String> importMap, String packageName) {
        JavaMethodNode node = new JavaMethodNode();
        node.setName(decl.getNameAsString());
        String signature = buildSignature(decl);
        node.setSignature(signature);
        node.setId(JavaMethodNode.buildId(classFqn, signature));
        node.setDeclaringClassFqn(classFqn);
        node.setModifiers(decl.getModifiers().stream()
            .map(m -> m.getKeyword().asString()).collect(Collectors.joining(" ")));
        node.setSourceCode(decl.toString());

        String returnFqn = resolveTypeName(decl.getType(), importMap, packageName);
        node.setReturnTypeFqn(returnFqn);

        int[] pos = {0};
        decl.getParameters().forEach(param -> {
            String typeFqn = resolveTypeName(param.getType(), importMap, packageName);
            if (typeFqn != null) {
                node.getParameters().add(new JavaMethodNode.ParameterRef(
                    typeFqn, param.getNameAsString(), pos[0]));
            }
            pos[0]++;
        });

        decl.getThrownExceptions().forEach(t -> {
            String fqn = resolveType(t.asString(), importMap, packageName);
            if (fqn != null) node.getExceptionFqns().add(fqn);
        });

        decl.getAnnotations().forEach(a ->
            node.getAnnotationFqns().add(resolveType(a.getNameAsString(), importMap, packageName)));

        decl.findAll(MethodCallExpr.class).forEach(call -> {
            try {
                ResolvedMethodDeclaration resolved = call.resolve();
                String targetClassFqn = resolved.declaringType().getQualifiedName();
                node.getCalls().add(new JavaMethodNode.MethodCall(targetClassFqn, call.getNameAsString()));
            } catch (UnsolvedSymbolException | UnsupportedOperationException | IllegalStateException e) {
                log.warn("Could not resolve call {}.{}(): {}",
                    call.getScope().map(Object::toString).orElse("this"),
                    call.getNameAsString(), e.getMessage());
                String scopeFqn = call.getScope()
                    .map(scope -> {
                        String scopeStr = scope.toString();
                        Optional<String> fieldFqn = decl.findAncestor(ClassOrInterfaceDeclaration.class)
                            .stream()
                            .flatMap(cls -> cls.getFields().stream())
                            .flatMap(f -> f.getVariables().stream()
                                .filter(v -> v.getNameAsString().equals(scopeStr))
                                .map(v -> resolveTypeName(f.getElementType(), importMap, packageName)))
                            .filter(Objects::nonNull)
                            .findFirst();
                        return fieldFqn.orElseGet(() -> resolveType(scopeStr, importMap, packageName));
                    })
                    .orElse("this");
                node.getCalls().add(new JavaMethodNode.MethodCall(scopeFqn, call.getNameAsString()));
            }
        });

        decl.findAll(ObjectCreationExpr.class).forEach(expr -> {
            try {
                ResolvedConstructorDeclaration resolved = expr.resolve();
                node.getInstantiates().add(resolved.declaringType().getQualifiedName());
            } catch (UnsolvedSymbolException | UnsupportedOperationException | IllegalStateException e) {
                String heuristic = resolveType(expr.getType().getNameAsString(), importMap, packageName);
                if (heuristic != null) node.getInstantiates().add(heuristic);
            }
        });

        decl.findAll(MethodReferenceExpr.class).forEach(ref -> {
            try {
                ResolvedMethodDeclaration resolved = ref.resolve();
                node.getCalls().add(new JavaMethodNode.MethodCall(
                    resolved.declaringType().getQualifiedName(), resolved.getName()));
            } catch (UnsolvedSymbolException | UnsupportedOperationException | IllegalStateException e) {
                String scopeFqn = ref.getScope() instanceof TypeExpr te
                    ? resolveType(te.getTypeAsString(), importMap, packageName)
                    : null;
                node.getCalls().add(new JavaMethodNode.MethodCall(scopeFqn, ref.getIdentifier()));
            }
        });

        return node;
    }

    private List<JavaFieldNode> parseFields(FieldDeclaration decl, String classFqn,
            Map<String, String> importMap, String packageName) {
        String typeFqn = resolveTypeName(decl.getElementType(), importMap, packageName);
        String modifiers = decl.getModifiers().stream()
            .map(m -> m.getKeyword().asString()).collect(Collectors.joining(" "));
        List<String> annotationFqns = decl.getAnnotations().stream()
            .map(a -> resolveType(a.getNameAsString(), importMap, packageName))
            .toList();

        return decl.getVariables().stream().map(var -> {
            JavaFieldNode field = new JavaFieldNode();
            field.setName(var.getNameAsString());
            field.setId(JavaFieldNode.buildId(classFqn, var.getNameAsString()));
            field.setTypeFqn(typeFqn);
            field.setModifiers(modifiers);
            field.setDeclaringClassFqn(classFqn);
            field.setAnnotationFqns(new ArrayList<>(annotationFqns));
            // Set raw type name (simple name, generics stripped) for use in synthetic setter signatures
            Type elementType = decl.getElementType();
            String raw;
            if (elementType.isPrimitiveType()) {
                raw = elementType.asPrimitiveType().asString();
            } else if (elementType.isClassOrInterfaceType()) {
                raw = elementType.asClassOrInterfaceType().getNameAsString();
            } else {
                raw = elementType.asString();
            }
            field.setRawTypeName(raw);
            return field;
        }).toList();
    }

    private Map<String, String> buildImportMap(CompilationUnit cu) {
        Map<String, String> map = new HashMap<>();
        for (ImportDeclaration imp : cu.getImports()) {
            if (!imp.isAsterisk() && !imp.isStatic()) {
                map.put(imp.getName().getIdentifier(), imp.getNameAsString());
            }
        }
        return map;
    }

    String resolveType(String simpleName, Map<String, String> importMap, String packageName) {
        if (simpleName == null || simpleName.isBlank()) return null;
        if (simpleName.contains(".")) return simpleName;
        if (importMap.containsKey(simpleName)) return importMap.get(simpleName);
        if (JAVA_LANG.contains(simpleName)) return "java.lang." + simpleName;
        return packageName.isEmpty() ? simpleName : packageName + "." + simpleName;
    }

    private String resolveTypeName(Type type, Map<String, String> importMap, String packageName) {
        if (type.isPrimitiveType() || type.isVoidType()) return null;
        if (type.isArrayType())
            return resolveTypeName(type.asArrayType().getComponentType(), importMap, packageName);
        if (type.isClassOrInterfaceType())
            return resolveType(type.asClassOrInterfaceType().getNameAsString(), importMap, packageName);
        return null;
    }

    private String buildSignature(MethodDeclaration decl) {
        String params = decl.getParameters().stream()
            .map(p -> {
                String typeName = p.getTypeAsString();
                int genericStart = typeName.indexOf('<');
                return genericStart >= 0 ? typeName.substring(0, genericStart) : typeName;
            })
            .collect(Collectors.joining(","));
        return decl.getNameAsString() + "(" + params + ")";
    }

    private String fqn(String packageName, String simpleName) {
        return packageName.isEmpty() ? simpleName : packageName + "." + simpleName;
    }
}
