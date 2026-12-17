package com.example.clientpc.render;

import com.example.clientpc.project.Project;
import com.example.clientpc.project.ProjectRepository;
import com.example.clientpc.project.ProjectStorage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RenderExportServiceTest {

    @TempDir
    Path tempDir;

    private ProjectStorage storage;
    private RenderExportService service;
    private Path projectDir;

    @BeforeEach
    void setUp() throws Exception {
        ProjectRepository projects = mock(ProjectRepository.class);
        when(projects.findById("p1")).thenReturn(Optional.of(new Project(
                "p1", "我的家", 1L, 2L, "original.png", "plan.png", "image/png",
                800, 600, "thumbnail.png",
                null, null, null, null, null, null, null,
                "{}", 1
        )));
        storage = new ProjectStorage(tempDir.resolve("projects").toString());
        projectDir = storage.projectDirectory("p1");
        Files.createDirectories(projectDir);
        service = new RenderExportService(
                projects,
                storage,
                new ObjectMapper(),
                "node",
                tempDir.resolve("sidecar").toString(),
                tempDir.resolve("pascal").toString(),
                "",
                60
        );
    }

    @Test
    void statusBecomesStaleWhenSceneModifiedAfterRenderGenerated() throws Exception {
        Files.writeString(projectDir.resolve("pascal.project.json"), """
                {"pascalProjectId":"fps-p1-a","annotationHash":"hash"}
                """);
        Files.write(projectDir.resolve("final.glb"), new byte[]{'g', 'l', 'T', 'F', 2, 0, 0, 0});
        Files.writeString(projectDir.resolve("render.meta.json"), """
                {"pascalProjectId":"fps-p1-a","renderHash":"render-hash","bytes":8,"generatedAt":1000}
                """);

        RenderStatus fresh = service.status("p1");
        assertThat(fresh.available()).isTrue();
        assertThat(fresh.stale()).isFalse();
        assertThat(fresh.renderHash()).isEqualTo("render-hash");

        Files.writeString(projectDir.resolve("pascal.project.json"), """
                {"pascalProjectId":"fps-p1-a","annotationHash":"hash","sceneModifiedAt":2000}
                """);
        RenderStatus stale = service.status("p1");
        assertThat(stale.available()).isTrue();
        assertThat(stale.stale()).isTrue();

        Files.writeString(projectDir.resolve("render.meta.json"), """
                {"pascalProjectId":"fps-p1-a","renderHash":"render-hash-2","bytes":8,"generatedAt":3000}
                """);
        RenderStatus regenerated = service.status("p1");
        assertThat(regenerated.stale()).isFalse();
        assertThat(regenerated.renderHash()).isEqualTo("render-hash-2");
    }
}
