package com.example.clientpc.project;

import com.example.clientpc.common.AnnotationDefaults;
import com.example.clientpc.project.dto.CalibrationRequest;
import com.example.clientpc.project.dto.ProjectRevisionSummary;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ProjectRevisionServiceTest {

    @TempDir
    Path tempDir;

    private ProjectRepository projects;
    private ProjectStorage storage;
    private ProjectRevisionRepository revisions;
    private ProjectService service;

    @BeforeEach
    void setUp() {
        projects = mock(ProjectRepository.class);
        storage = mock(ProjectStorage.class);
        revisions = mock(ProjectRevisionRepository.class);
        service = new ProjectService(projects, storage, new ObjectMapper(), revisions);
    }

    @Test
    void createRecordsInitialRevision() {
        when(projects.findById(anyString())).thenAnswer(invocation -> Optional.of(
                project(invocation.getArgument(0), "我的项目", AnnotationDefaults.EMPTY_ANNOTATION, 0)));

        service.create(new com.example.clientpc.project.dto.CreateProjectRequest("我的项目"));

        verify(revisions).insert(
                anyString(), eq(0), eq("create"), eq("创建项目"), eq(AnnotationDefaults.EMPTY_ANNOTATION),
                isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), anyLong());
    }

    @Test
    void saveAnnotationStoresSourceNoteAndSnapshot() {
        String json = "{\"nodes\":[],\"walls\":[],\"openings\":[]}";
        when(projects.findById("p1")).thenReturn(Optional.of(project("p1", "我的家", AnnotationDefaults.EMPTY_ANNOTATION, 3)));

        int revision = service.saveAnnotation("p1", json, "correction", "自动修正");

        assertThat(revision).isEqualTo(4);
        verify(projects).updateAnnotation(eq("p1"), eq(json), eq(4), anyLong());
        verify(revisions).insert(
                eq("p1"), eq(4), eq("correction"), eq("自动修正"), eq(json),
                isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), anyLong());
    }

    @Test
    void saveCalibrationRecordsCalibrationSnapshot() {
        Project withCalibration = new Project(
                "p1", "我的家", 100L, 200L,
                "original.png", "plan.png", "image/png", 800, 600, "thumbnail.png",
                "twoPoint", 10.0, 20.0, 110.0, 20.0, 2000, 20.0,
                AnnotationDefaults.EMPTY_ANNOTATION, 2);
        when(projects.findById("p1")).thenReturn(Optional.of(withCalibration));

        service.saveCalibration("p1", new CalibrationRequest(
                "twoPoint", new double[]{10, 20}, new double[]{110, 20}, 2000));

        verify(revisions).insert(
                eq("p1"), eq(2), eq("calibration"), eq("保存定标"), eq(AnnotationDefaults.EMPTY_ANNOTATION),
                eq("twoPoint"), eq(10.0), eq(20.0), eq(110.0), eq(20.0), eq(2000), eq(20.0), anyLong());
    }

    @Test
    void uploadPlanResetsRevisionHistory() {
        when(projects.findById("p1")).thenReturn(Optional.of(project("p1", "我的家", "{\"walls\":[1]}", 5)));
        MockMultipartFile file = new MockMultipartFile("file", "plan.png", "image/png", new byte[]{1, 2});
        when(storage.savePlan("p1", file)).thenReturn(new ProjectStorage.StoredImage(
                "original.png", "plan.png", "image/png", 800, 600, "thumbnail.png"));

        service.uploadPlan("p1", file);

        verify(revisions).deleteByProjectId("p1");
        verify(revisions).insert(
                eq("p1"), eq(0), eq("plan"), eq("上传户型图（重置标注与定标）"), eq(AnnotationDefaults.EMPTY_ANNOTATION),
                isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), anyLong());
    }

    @Test
    void revisionsMapStoredSnapshotsToSummariesWithCounts() {
        String annotationJson = """
                {"nodes":[],"walls":[{"id":"w1"},{"id":"w2"}],
                 "openings":[{"id":"o1"}],
                 "rooms":[{"id":"r1"},{"id":"r2"},{"id":"r3"}]}
                """;
        when(projects.findById("p1")).thenReturn(Optional.of(project("p1", "我的家", annotationJson, 3)));
        when(revisions.findByProjectId("p1")).thenReturn(List.of(
                new ProjectRevision(2L, "p1", 3, "save", "保存标注", annotationJson,
                        null, null, null, null, null, null, null, 300L),
                new ProjectRevision(1L, "p1", 2, "correction", "自动修正", annotationJson,
                        null, null, null, null, null, null, null, 200L)
        ));

        List<ProjectRevisionSummary> result = service.revisions("p1");

        assertThat(result).hasSize(2);
        assertThat(result.get(0).id()).isEqualTo(2L);
        assertThat(result.get(0).revision()).isEqualTo(3);
        assertThat(result.get(0).source()).isEqualTo("save");
        assertThat(result.get(0).wallCount()).isEqualTo(2);
        assertThat(result.get(0).openingCount()).isEqualTo(1);
        assertThat(result.get(0).roomCount()).isEqualTo(3);
    }

    @Test
    void restoreRevisionRestoresSnapshotAndAppendsRollbackRevision() {
        String snapshotJson = "{\"nodes\":[],\"walls\":[{\"id\":\"w1\"}],\"openings\":[],\"rooms\":[]}";
        when(projects.findById("p1")).thenReturn(Optional.of(project("p1", "我的家", "{\"walls\":[]}", 5)));
        when(revisions.findByIdAndProjectId(11L, "p1")).thenReturn(Optional.of(
                new ProjectRevision(11L, "p1", 4, "save", "自动修正", snapshotJson,
                        "twoPoint", 1.0, 2.0, 3.0, 4.0, 5000, 12.5, 400L)));

        service.restoreRevision("p1", 11L);

        verify(projects).restoreSnapshot(
                eq("p1"), eq(snapshotJson), eq("twoPoint"),
                eq(1.0), eq(2.0), eq(3.0), eq(4.0), eq(5000), eq(12.5), eq(6), anyLong());
        verify(revisions).insert(
                eq("p1"), eq(6), eq("rollback"), org.mockito.ArgumentMatchers.contains("回滚到版本 #4"),
                eq(snapshotJson), eq("twoPoint"),
                eq(1.0), eq(2.0), eq(3.0), eq(4.0), eq(5000), eq(12.5), anyLong());
    }

    @Test
    void restoreRevisionRejectsUnknownSnapshot() {
        when(projects.findById("p1")).thenReturn(Optional.of(project("p1", "我的家", "{}", 5)));
        when(revisions.findByIdAndProjectId(99L, "p1")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.restoreRevision("p1", 99L))
                .isInstanceOf(com.example.clientpc.common.LocalApiException.class)
                .hasMessageContaining("历史版本不存在");
    }

    private static Project project(String id, String name, String annotationJson, int revision) {
        return new Project(
                id, name, 100L, 200L,
                "original.png", "plan.png", "image/png", 800, 600, "thumbnail.png",
                null, null, null, null, null, null, null,
                annotationJson, revision);
    }
}
