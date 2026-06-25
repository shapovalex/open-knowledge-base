package com.oshapovalov.openknowledgebase.service;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.symbolsolver.JavaSymbolSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver;
import com.oshapovalov.openknowledgebase.model.JavaClassKind;
import com.oshapovalov.openknowledgebase.model.JavaClassNode;
import com.oshapovalov.openknowledgebase.model.JavaMethodNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;

class JavaParserServiceTest {
    private JavaParserService service;

    @BeforeEach
    void setUp() { service = new JavaParserService(); }

    @Test
    void parseFile_simpleClass_extractsClassMetadata(@TempDir Path dir) throws Exception {
        File file = writeJava(dir, "Greeter.java", """
            package com.example;
            public class Greeter {
                public void greet(String name) {
                    System.out.println(name);
                }
            }
            """);

        List<JavaClassNode> result = service.parseFile(file, new JavaParser());

        assertThat(result).hasSize(1);
        JavaClassNode cls = result.get(0);
        assertThat(cls.getFullyQualifiedName()).isEqualTo("com.example.Greeter");
        assertThat(cls.getSimpleName()).isEqualTo("Greeter");
        assertThat(cls.getKind()).isEqualTo(JavaClassKind.CLASS);
        assertThat(cls.getFilePath()).isEqualTo(file.getAbsolutePath());
        assertThat(cls.isResolved()).isTrue();
        assertThat(cls.getSourceCode()).contains("class Greeter");
    }

    @Test
    void parseFile_classWithImportedSuperclass_resolvesSuperFqn(@TempDir Path dir) throws Exception {
        File file = writeJava(dir, "MyService.java", """
            package com.example;
            import com.base.BaseService;
            public class MyService extends BaseService {}
            """);

        JavaClassNode cls = service.parseFile(file, new JavaParser()).get(0);

        assertThat(cls.getSuperClassFqn()).isEqualTo("com.base.BaseService");
    }

    @Test
    void parseFile_classImplementsInterface_resolvesInterfaceFqn(@TempDir Path dir) throws Exception {
        File file = writeJava(dir, "MyRepo.java", """
            package com.example;
            import com.api.Repository;
            public class MyRepo implements Repository {}
            """);

        JavaClassNode cls = service.parseFile(file, new JavaParser()).get(0);

        assertThat(cls.getInterfaceFqns()).containsExactly("com.api.Repository");
    }

    @Test
    void parseFile_method_extractsParametersAndReturnType(@TempDir Path dir) throws Exception {
        File file = writeJava(dir, "Calculator.java", """
            package com.example;
            import com.model.Result;
            public class Calculator {
                public Result add(int a, String label) {
                    return null;
                }
            }
            """);

        JavaClassNode cls = service.parseFile(file, new JavaParser()).get(0);
        assertThat(cls.getMethods()).hasSize(1);

        JavaMethodNode method = cls.getMethods().get(0);
        assertThat(method.getName()).isEqualTo("add");
        assertThat(method.getReturnTypeFqn()).isEqualTo("com.model.Result");
        assertThat(method.getParameters()).hasSize(1); // int is skipped (primitive)
        assertThat(method.getParameters().get(0).typeFqn()).isEqualTo("java.lang.String");
        assertThat(method.getParameters().get(0).paramName()).isEqualTo("label");
        assertThat(method.getDeclaringClassFqn()).isEqualTo("com.example.Calculator");
        assertThat(method.getSourceCode()).contains("public Result add");
    }

    @Test
    void parseFile_methodThrowsException_capturesExceptionFqn(@TempDir Path dir) throws Exception {
        File file = writeJava(dir, "Validator.java", """
            package com.example;
            public class Validator {
                public void validate(String input) throws IllegalArgumentException {}
            }
            """);

        JavaMethodNode method = service.parseFile(file, new JavaParser()).get(0).getMethods().get(0);
        assertThat(method.getExceptionFqns()).containsExactly("java.lang.IllegalArgumentException");
    }

    @Test
    void parseFile_field_extractedWithType(@TempDir Path dir) throws Exception {
        File file = writeJava(dir, "Service.java", """
            package com.example;
            import com.repo.UserRepo;
            public class Service {
                private UserRepo userRepo;
            }
            """);

        JavaClassNode cls = service.parseFile(file, new JavaParser()).get(0);
        assertThat(cls.getFields()).hasSize(1);
        assertThat(cls.getFields().get(0).getName()).isEqualTo("userRepo");
        assertThat(cls.getFields().get(0).getTypeFqn()).isEqualTo("com.repo.UserRepo");
    }

    @Test
    void parseFile_interface_kindIsInterface(@TempDir Path dir) throws Exception {
        File file = writeJava(dir, "MyInterface.java", """
            package com.example;
            public interface MyInterface {}
            """);

        assertThat(service.parseFile(file, new JavaParser()).get(0).getKind()).isEqualTo(JavaClassKind.INTERFACE);
    }

    @Test
    void parseFile_enum_kindIsEnum(@TempDir Path dir) throws Exception {
        File file = writeJava(dir, "Color.java", """
            package com.example;
            public enum Color { RED, GREEN, BLUE }
            """);

        assertThat(service.parseFile(file, new JavaParser()).get(0).getKind()).isEqualTo(JavaClassKind.ENUM);
    }

    @Test
    void parseFile_methodCallSameClass_capturedAsCall(@TempDir Path dir) throws Exception {
        File file = writeJava(dir, "Processor.java", """
            package com.example;
            public class Processor {
                public void run() { validate(); }
                private void validate() {}
            }
            """);

        JavaMethodNode runMethod = service.parseFile(file, new JavaParser()).get(0).getMethods().stream()
            .filter(m -> m.getName().equals("run")).findFirst().orElseThrow();
        assertThat(runMethod.getCalls())
            .anyMatch(c -> c.methodName().equals("validate") && "this".equals(c.targetClassFqn()));
    }

    @Test
    void parseFile_samePackageMethodCall_symbolSolverResolvesCorrectClassFqn(@TempDir Path dir)
            throws Exception {
        // JavaParserTypeSolver requires package-directory structure
        Path pkgDir = dir.resolve("com/example");
        Files.createDirectories(pkgDir);

        writeJava(pkgDir, "UserService.java", """
            package com.example;
            public class UserService {
                public void save(String name) {}
            }
            """);
        File callerFile = writeJava(pkgDir, "OrderService.java", """
            package com.example;
            public class OrderService {
                private UserService userService;
                public void process() {
                    userService.save("test");
                }
            }
            """);

        CombinedTypeSolver solver = new CombinedTypeSolver();
        solver.add(new ReflectionTypeSolver(false));
        solver.add(new JavaParserTypeSolver(dir)); // dir = source root (parent of com/example)
        ParserConfiguration config = new ParserConfiguration()
            .setSymbolResolver(new JavaSymbolSolver(solver));
        JavaParser parser = new JavaParser(config);

        JavaClassNode cls = service.parseFile(callerFile, parser).get(0);
        JavaMethodNode processMethod = cls.getMethods().stream()
            .filter(m -> m.getName().equals("process"))
            .findFirst().orElseThrow();

        assertThat(processMethod.getCalls())
            .anyMatch(c -> "save".equals(c.methodName())
                        && "com.example.UserService".equals(c.targetClassFqn()));
    }

    @Test
    void parseFile_field_rawTypeNameSetToSimpleName(@TempDir Path dir) throws Exception {
        File file = writeJava(dir, "Service.java", """
            package com.example;
            import java.util.List;
            public class Service {
                private String name;
                private boolean active;
                private List<String> items;
            }
            """);

        JavaClassNode cls = service.parseFile(file, new JavaParser()).get(0);

        assertThat(cls.getFields())
            .filteredOn(f -> f.getName().equals("name"))
            .singleElement().satisfies(f -> assertThat(f.getRawTypeName()).isEqualTo("String"));
        assertThat(cls.getFields())
            .filteredOn(f -> f.getName().equals("active"))
            .singleElement().satisfies(f -> assertThat(f.getRawTypeName()).isEqualTo("boolean"));
        assertThat(cls.getFields())
            .filteredOn(f -> f.getName().equals("items"))
            .singleElement().satisfies(f -> assertThat(f.getRawTypeName()).isEqualTo("List"));
    }

    @Test
    void parseFile_fieldMethodCall_fallbackResolvesFieldTypeFqn(@TempDir Path dir) throws Exception {
        // No symbol solver → triggers fallback. Verifies the fallback uses the field's declared
        // type rather than treating the variable name as a class name.
        File file = writeJava(dir, "Dispatcher.java", """
            package com.example;
            import com.other.Worker;
            public class Dispatcher {
                private Worker worker;
                public void dispatch(String msg) {
                    worker.doWork(msg);
                }
            }
            """);

        JavaClassNode cls = service.parseFile(file, new JavaParser()).get(0);
        JavaMethodNode dispatchMethod = cls.getMethods().stream()
            .filter(m -> m.getName().equals("dispatch"))
            .findFirst().orElseThrow();

        assertThat(dispatchMethod.getCalls())
            .anyMatch(c -> "doWork".equals(c.methodName())
                        && "com.other.Worker".equals(c.targetClassFqn()));
    }

    @Test
    void parseFile_methodCreatesObject_capturedInInstantiates(@TempDir Path dir) throws Exception {
        File file = writeJava(dir, "Factory.java", """
            package com.example;
            import com.model.Product;
            public class Factory {
                public void create() {
                    new Product();
                }
            }
            """);

        JavaMethodNode method = service.parseFile(file, new JavaParser()).get(0).getMethods().get(0);

        assertThat(method.getInstantiates()).contains("com.model.Product");
    }

    @Test
    void parseFile_methodCreatesObjectInline_heuristicFallback(@TempDir Path dir) throws Exception {
        File file = writeJava(dir, "Builder.java", """
            package com.example;
            public class Builder {
                public void init() {
                    new StringBuilder();
                }
            }
            """);

        JavaMethodNode method = service.parseFile(file, new JavaParser()).get(0).getMethods().get(0);

        assertThat(method.getInstantiates()).contains("java.lang.StringBuilder");
    }

    @Test
    void parseFile_methodReference_capturedInCalls(@TempDir Path dir) throws Exception {
        File file = writeJava(dir, "Processor.java", """
            package com.example;
            import java.util.List;
            import java.util.function.Function;
            public class Processor {
                public void run() {
                    Function<String, String> f = String::toUpperCase;
                }
            }
            """);

        JavaMethodNode method = service.parseFile(file, new JavaParser()).get(0).getMethods().get(0);

        assertThat(method.getCalls()).anyMatch(c -> c.methodName().equals("toUpperCase"));
    }

    private File writeJava(Path dir, String filename, String content) throws IOException {
        Path file = dir.resolve(filename);
        Files.writeString(file, content);
        return file.toFile();
    }
}
