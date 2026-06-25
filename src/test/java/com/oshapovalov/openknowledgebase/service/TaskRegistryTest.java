package com.oshapovalov.openknowledgebase.service;

import com.oshapovalov.openknowledgebase.model.TaskStatus;
import com.oshapovalov.openknowledgebase.model.TaskStatusEnum;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Optional;
import static org.assertj.core.api.Assertions.assertThat;

class TaskRegistryTest {
    private TaskRegistry registry;

    @BeforeEach
    void setUp() { registry = new TaskRegistry(); }

    @Test
    void createTask_returnsNewTaskWithPendingStatus() {
        String taskId = registry.createTask("JAVA_INDEXING", "/some/path");
        Optional<TaskStatus> task = registry.getTask(taskId);
        assertThat(task).isPresent();
        assertThat(task.get().status()).isEqualTo(TaskStatusEnum.PENDING);
        assertThat(task.get().type()).isEqualTo("JAVA_INDEXING");
        assertThat(task.get().path()).isEqualTo("/some/path");
        assertThat(task.get().filesFound()).isZero();
        assertThat(task.get().filesProcessed()).isZero();
        assertThat(task.get().errors()).isEmpty();
    }

    @Test
    void updateStatus_changesTaskStatus() {
        String taskId = registry.createTask("JAVA_INDEXING", "/some/path");
        registry.updateStatus(taskId, TaskStatusEnum.RUNNING);
        assertThat(registry.getTask(taskId).get().status()).isEqualTo(TaskStatusEnum.RUNNING);
    }

    @Test
    void setFilesFound_updatesCount() {
        String taskId = registry.createTask("JAVA_INDEXING", "/some/path");
        registry.setFilesFound(taskId, 42);
        assertThat(registry.getTask(taskId).get().filesFound()).isEqualTo(42);
    }

    @Test
    void incrementFilesProcessed_incrementsEachCall() {
        String taskId = registry.createTask("JAVA_INDEXING", "/some/path");
        registry.incrementFilesProcessed(taskId);
        registry.incrementFilesProcessed(taskId);
        assertThat(registry.getTask(taskId).get().filesProcessed()).isEqualTo(2);
    }

    @Test
    void addError_appendsToErrorList() {
        String taskId = registry.createTask("JAVA_INDEXING", "/some/path");
        registry.addError(taskId, "Foo.java", "parse failed");
        assertThat(registry.getTask(taskId).get().errors())
            .hasSize(1)
            .first()
            .satisfies(e -> {
                assertThat(e.file()).isEqualTo("Foo.java");
                assertThat(e.message()).isEqualTo("parse failed");
            });
    }

    @Test
    void getAllTasks_returnsAllCreatedTasks() {
        registry.createTask("JAVA_INDEXING", "/path/a");
        registry.createTask("JAVA_INDEXING", "/path/b");
        assertThat(registry.getAllTasks()).hasSize(2);
    }

    @Test
    void getTask_unknownId_returnsEmpty() {
        assertThat(registry.getTask("nonexistent")).isEmpty();
    }

    @Test
    void createTask_withDatabase_snapshotIncludesDatabase() {
        String id = registry.createTask("JAVA_INDEXING", "/path", "my-db");
        assertThat(registry.getTask(id)).isPresent()
            .hasValueSatisfying(t -> assertThat(t.database()).isEqualTo("my-db"));
    }

    @Test
    void createTask_withoutDatabase_defaultsToNeo4j() {
        String id = registry.createTask("JAVA_INDEXING", "/path");
        assertThat(registry.getTask(id).get().database()).isEqualTo("neo4j");
    }

    @Test
    void setClassesFound_updatesCount() {
        String id = registry.createTask("ENRICHMENT", "/na");
        registry.setClassesFound(id, 7);
        assertThat(registry.getTask(id).get().classesFound()).isEqualTo(7);
    }

    @Test
    void incrementClassesProcessed_incrementsEachCall() {
        String id = registry.createTask("ENRICHMENT", "/na");
        registry.incrementClassesProcessed(id);
        registry.incrementClassesProcessed(id);
        assertThat(registry.getTask(id).get().classesProcessed()).isEqualTo(2);
    }

    @Test
    void setMethodsFound_updatesCount() {
        String id = registry.createTask("ENRICHMENT", "/na");
        registry.setMethodsFound(id, 3);
        assertThat(registry.getTask(id).get().methodsFound()).isEqualTo(3);
    }

    @Test
    void incrementMethodsProcessed_incrementsEachCall() {
        String id = registry.createTask("ENRICHMENT", "/na");
        registry.incrementMethodsProcessed(id);
        assertThat(registry.getTask(id).get().methodsProcessed()).isEqualTo(1);
    }

    @Test
    void setFieldsFound_updatesCount() {
        String id = registry.createTask("ENRICHMENT", "/na");
        registry.setFieldsFound(id, 5);
        assertThat(registry.getTask(id).get().fieldsFound()).isEqualTo(5);
    }

    @Test
    void incrementFieldsProcessed_incrementsEachCall() {
        String id = registry.createTask("ENRICHMENT", "/na");
        registry.incrementFieldsProcessed(id);
        assertThat(registry.getTask(id).get().fieldsProcessed()).isEqualTo(1);
    }
}
