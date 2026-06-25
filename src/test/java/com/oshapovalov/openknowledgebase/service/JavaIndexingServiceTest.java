package com.oshapovalov.openknowledgebase.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class JavaIndexingServiceTest {

    @Test
    void detectSourceRoots_standardGradleLayout_findsMainJavaAndRoot(@TempDir Path dir) throws Exception {
        Path srcMainJava = dir.resolve("src/main/java");
        Files.createDirectories(srcMainJava);

        List<Path> roots = JavaIndexingService.detectSourceRoots(dir.toString());

        assertThat(roots).contains(srcMainJava);
        assertThat(roots).contains(dir); // fallback root always included when it exists
    }

    @Test
    void detectSourceRoots_noSubDirs_returnsOnlyRoot(@TempDir Path dir) {
        List<Path> roots = JavaIndexingService.detectSourceRoots(dir.toString());

        assertThat(roots).containsExactly(dir);
    }

    @Test
    void detectClassDirectories_gradleOutput_findsClassDir(@TempDir Path dir) throws Exception {
        Path classDir = dir.resolve("build/classes/java/main");
        Files.createDirectories(classDir);

        List<Path> dirs = JavaIndexingService.detectClassDirectories(dir.toString());

        assertThat(dirs).containsExactly(classDir);
    }

    @Test
    void detectClassDirectories_mavenOutput_findsTargetClasses(@TempDir Path dir) throws Exception {
        Path classDir = dir.resolve("target/classes");
        Files.createDirectories(classDir);

        List<Path> dirs = JavaIndexingService.detectClassDirectories(dir.toString());

        assertThat(dirs).containsExactly(classDir);
    }

    @Test
    void detectClassDirectories_noOutput_returnsEmpty(@TempDir Path dir) {
        List<Path> dirs = JavaIndexingService.detectClassDirectories(dir.toString());

        assertThat(dirs).isEmpty();
    }
}
