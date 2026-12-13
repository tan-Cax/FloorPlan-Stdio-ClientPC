package com.example.clientpc.business;

import com.example.clientpc.api.project.CalibrationRequest;
import com.example.clientpc.api.project.CreateProjectRequest;
import com.example.clientpc.api.project.ProjectDetailResponse;
import com.example.clientpc.api.project.ProjectSummaryResponse;
import com.example.clientpc.api.project.RenameProjectRequest;
import com.example.clientpc.api.project.StoredFile;
import com.example.clientpc.common.AnnotationDefaults;
import com.example.clientpc.common.LocalApiException;
import com.example.clientpc.domain.entity.Project;
import com.example.clientpc.domain.repository.ProjectRepository;
import com.example.clientpc.storage.ProjectStorage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ProjectServiceTest {

    @TempDir
    Path tempDir;

    private ProjectRepository projects;
    private ProjectStorage storage;
    private ProjectService service;

    @BeforeEach
    void setUp() {
        projects = mock(ProjectRepository.class);
        storage = mock(ProjectStorage.class);
        service = new ProjectService(projects, storage, new ObjectMapper());
    }

    @Test
    void listMapsProjectsToSummaries() {
        Project planned = new Project(
                "p1", "Planned", 1_000L, 2_000L,
                "original.png", "plan.png", "image/png", 800, 600, "thumbnail.png",
                null, null, null, null, null, null, null,
                AnnotationDefaults.EMPTY_ANNOTATION, 0
        );
        Project empty = new Project(
                "p2", "Empty", 1_000L, 1_500L,
                null, null, null, null, null, null,
                null, null, null, null, null, null, null,
                AnnotationDefaults.EMPTY_ANNOTATION, 0
        );
        when(projects.findAll()).thenReturn(List.of(planned, empty));

        List<ProjectSummaryResponse> summaries = service.list();

        assertThat(summaries).hasSize(2);
        ProjectSummaryResponse first = summaries.get(0);
        assertThat(first.id()).isEqualTo("p1");
        assertThat(first.thumbnailUrl()).isEqualTo("/api/projects/p1/thumbnail?v=2000");
        assertThat(first.planWidth()).isEqualTo(800);
        assertThat(first.planHeight()).isEqualTo(600);
        assertThat(first.hasPlan()).isTrue();
        assertThat(first.calibrated()).isFalse();

        ProjectSummaryResponse second = summaries.get(1);
        assertThat(second.thumbnailUrl()).isNull();
        assertThat(second.hasPlan()).isFalse();
    }

    @Test
    void listReportsCalibratedWhenMmPerPxExists() {
        Project calibrated = new Project(
                "p1", "Calibrated", 1_000L, 2_000L,
                "original.png", "plan.png", "image/png", 800, 600, "thumbnail.png",
                "twoPoint", 0.0, 0.0, 10.0, 0.0, 1_000, 100.0,
                AnnotationDefaults.EMPTY_ANNOTATION, 0
        );
        when(projects.findAll()).thenReturn(List.of(calibrated));

        assertThat(service.list().get(0).calibrated()).isTrue();
    }

    @Test
    void createTrimsNameGeneratesIdAndReturnsDetail() {
        when(projects.findById(anyString())).thenAnswer(invocation -> {
            String id = invocation.getArgument(0);
            return Optional.of(new Project(
                    id, "我的项目", 1_000L, 1_000L,
                    null, null, null, null, null, null,
                    null, null, null, null, null, null, null,
                    AnnotationDefaults.EMPTY_ANNOTATION, 0
            ));
        });

        ProjectDetailResponse response = service.create(new CreateProjectRequest("  我的项目  "));

        ArgumentCaptor<String> id = ArgumentCaptor.forClass(String.class);
        verify(projects).insert(id.capture(), eq("我的项目"), anyLong());
        assertThat(id.getValue()).hasSize(32).doesNotContain("-");
        assertThat(response.id()).isEqualTo(id.getValue());
        assertThat(response.name()).isEqualTo("我的项目");
    }

    @Test
    void detailRejectsUnknownProject() {
        when(projects.findById("missing")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.detail("missing"))
                .isInstanceOfSatisfying(LocalApiException.class, ex -> {
                    assertThat(ex.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
                    assertThat(ex.getMessage()).isEqualTo("项目不存在");
                });
    }

    @Test
    void renameTrimsNameAndUpdatesRepository() {
        when(projects.findById("p1")).thenReturn(Optional.of(emptyProject()));

        service.rename("p1", new RenameProjectRequest("  新名称  "));

        verify(projects).updateName(eq("p1"), eq("新名称"), anyLong());
    }

    @Test
    void deleteRemovesDatabaseRecordAndStoredFiles() {
        when(projects.findById("p1")).thenReturn(Optional.of(emptyProject()));

        service.delete("p1");

        verify(projects).delete("p1");
        verify(storage).deleteProject("p1");
    }

    @Test
    void deleteRejectsUnknownProjectWithoutTouchingStorage() {
        when(projects.findById("missing")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.delete("missing"))
                .isInstanceOf(LocalApiException.class);

        verify(projects, never()).delete(anyString());
        verifyNoInteractions(storage);
    }

    @Test
    void uploadPlanStoresImageAndUpdatesProjectMetadata() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "plan.png", "image/png", new byte[]{1, 2, 3}
        );
        when(projects.findById("p1")).thenReturn(Optional.of(emptyProject()));
        when(storage.savePlan("p1", file)).thenReturn(new ProjectStorage.StoredImage(
                "original.png", "plan.png", "image/png", 800, 600, "thumbnail.png"
        ));

        ProjectDetailResponse response = service.uploadPlan("p1", file);

        verify(projects).updatePlan(
                eq("p1"),
                eq("original.png"),
                eq("plan.png"),
                eq("image/png"),
                eq(800),
                eq(600),
                eq("thumbnail.png"),
                anyLong()
        );
        assertThat(response.id()).isEqualTo("p1");
    }

    @Test
    void saveCalibrationComputesMillimetresPerPixel() {
        when(projects.findById("p1")).thenReturn(Optional.of(emptyProject()));

        service.saveCalibration("p1", new CalibrationRequest(
                "twoPoint",
                new double[]{0, 0},
                new double[]{3, 4},
                5_000
        ));

        verify(projects).updateCalibration(
                eq("p1"),
                eq("twoPoint"),
                eq(0.0),
                eq(0.0),
                eq(3.0),
                eq(4.0),
                eq(5_000),
                eq(1_000.0),
                anyLong()
        );
    }

    @Test
    void saveCalibrationRejectsUnsupportedMode() {
        when(projects.findById("p1")).thenReturn(Optional.of(emptyProject()));

        assertThatThrownBy(() -> service.saveCalibration("p1", new CalibrationRequest(
                "singlePoint",
                new double[]{0, 0},
                new double[]{10, 0},
                1_000
        )))
                .isInstanceOfSatisfying(LocalApiException.class, ex -> {
                    assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(ex.getMessage()).isEqualTo("当前仅支持两点定标");
                });

        verify(projects, never()).updateCalibration(
                anyString(), anyString(), anyDouble(), anyDouble(),
                anyDouble(), anyDouble(), anyInt(), anyDouble(), anyLong()
        );
    }

    @Test
    void saveCalibrationRejectsPointsCloserThanOnePixel() {
        when(projects.findById("p1")).thenReturn(Optional.of(emptyProject()));

        assertThatThrownBy(() -> service.saveCalibration("p1", new CalibrationRequest(
                "twoPoint",
                new double[]{0, 0},
                new double[]{0.5, 0},
                1_000
        )))
                .isInstanceOfSatisfying(LocalApiException.class, ex -> {
                    assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(ex.getMessage()).isEqualTo("定标两点距离过近");
                });
    }

    @Test
    void saveCalibrationRejectsUnreasonablyLargeRealLength() {
        when(projects.findById("p1")).thenReturn(Optional.of(emptyProject()));

        assertThatThrownBy(() -> service.saveCalibration("p1", new CalibrationRequest(
                "twoPoint",
                new double[]{0, 0},
                new double[]{100, 0},
                1_000_001
        )))
                .isInstanceOfSatisfying(LocalApiException.class, ex -> {
                    assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(ex.getMessage()).isEqualTo("真实长度过大");
                });
    }

    @Test
    void getAnnotationFallsBackToDefaultWhenMissingOrBlank() {
        Project missing = new Project(
                "p1", "P", 1_000L, 2_000L,
                null, null, null, null, null, null,
                null, null, null, null, null, null, null,
                null, 0
        );
        Project blank = new Project(
                "p2", "P", 1_000L, 2_000L,
                null, null, null, null, null, null,
                null, null, null, null, null, null, null,
                "   ", 0
        );
        when(projects.findById("p1")).thenReturn(Optional.of(missing));
        when(projects.findById("p2")).thenReturn(Optional.of(blank));

        assertThat(service.getAnnotation("p1")).isEqualTo(AnnotationDefaults.EMPTY_ANNOTATION);
        assertThat(service.getAnnotation("p2")).isEqualTo(AnnotationDefaults.EMPTY_ANNOTATION);
    }

    @Test
    void getAnnotationReturnsStoredJson() {
        Project project = new Project(
                "p1", "P", 1_000L, 2_000L,
                null, null, null, null, null, null,
                null, null, null, null, null, null, null,
                "{\"nodes\":[{\"id\":\"n1\"}],\"walls\":[],\"openings\":[]}", 2
        );
        when(projects.findById("p1")).thenReturn(Optional.of(project));

        assertThat(service.getAnnotation("p1")).contains("\"n1\"");
    }

    @Test
    void saveAnnotationIncrementsRevision() {
        when(projects.findById("p1")).thenReturn(Optional.of(projectWithRevision(3)));
        String json = "{\"nodes\":[],\"walls\":[],\"openings\":[]}";

        int revision = service.saveAnnotation("p1", json);

        assertThat(revision).isEqualTo(4);
        verify(projects).updateAnnotation(eq("p1"), eq(json), eq(4), anyLong());
    }

    @Test
    void saveAnnotationRejectsBlankPayload() {
        when(projects.findById("p1")).thenReturn(Optional.of(projectWithRevision(0)));

        assertThatThrownBy(() -> service.saveAnnotation("p1", "   "))
                .isInstanceOfSatisfying(LocalApiException.class, ex -> {
                    assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(ex.getMessage()).isEqualTo("标注数据不能为空");
                });
    }

    @Test
    void saveAnnotationRejectsPayloadLargerThanFiveMegabytes() {
        when(projects.findById("p1")).thenReturn(Optional.of(projectWithRevision(0)));

        assertThatThrownBy(() -> service.saveAnnotation("p1", "a".repeat(5_000_001)))
                .isInstanceOfSatisfying(LocalApiException.class, ex -> {
                    assertThat(ex.getStatus()).isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE);
                    assertThat(ex.getMessage()).isEqualTo("标注数据过大");
                });
    }

    @Test
    void saveAnnotationRejectsMalformedJson() {
        when(projects.findById("p1")).thenReturn(Optional.of(projectWithRevision(0)));

        assertThatThrownBy(() -> service.saveAnnotation("p1", "{not-json"))
                .isInstanceOfSatisfying(LocalApiException.class, ex -> {
                    assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(ex.getMessage()).isEqualTo("标注 JSON 格式不正确");
                });
    }

    @Test
    void saveAnnotationRejectsJsonThatIsNotAnObject() {
        when(projects.findById("p1")).thenReturn(Optional.of(projectWithRevision(0)));

        assertThatThrownBy(() -> service.saveAnnotation("p1", "[]"))
                .isInstanceOfSatisfying(LocalApiException.class, ex -> {
                    assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(ex.getMessage()).isEqualTo("标注数据必须是 JSON 对象");
                });
    }

    @Test
    void planFileReturnsStoredPathAndContentType() {
        Project project = new Project(
                "p1", "P", 1_000L, 2_000L,
                "original.png", "plan.png", "image/png", 800, 600, "thumbnail.png",
                null, null, null, null, null, null, null,
                AnnotationDefaults.EMPTY_ANNOTATION, 0
        );
        Path path = tempDir.resolve("original.png");
        when(projects.findById("p1")).thenReturn(Optional.of(project));
        when(storage.resolve("p1", "original.png")).thenReturn(path);

        StoredFile file = service.planFile("p1");

        assertThat(file.path()).isEqualTo(path);
        assertThat(file.contentType()).isEqualTo("image/png");
    }

    @Test
    void planFileDefaultsToPngWhenContentTypeIsMissing() {
        Project project = new Project(
                "p1", "P", 1_000L, 2_000L,
                "original.png", "plan.png", null, 800, 600, "thumbnail.png",
                null, null, null, null, null, null, null,
                AnnotationDefaults.EMPTY_ANNOTATION, 0
        );
        when(projects.findById("p1")).thenReturn(Optional.of(project));
        when(storage.resolve("p1", "original.png")).thenReturn(tempDir.resolve("original.png"));

        assertThat(service.planFile("p1").contentType()).isEqualTo("image/png");
    }

    @Test
    void planFileRejectsProjectWithoutUploadedPlan() {
        when(projects.findById("p1")).thenReturn(Optional.of(emptyProject()));

        assertThatThrownBy(() -> service.planFile("p1"))
                .isInstanceOfSatisfying(LocalApiException.class, ex -> {
                    assertThat(ex.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
                    assertThat(ex.getMessage()).isEqualTo("尚未上传户型图");
                });
    }

    @Test
    void thumbnailFileReturnsThumbnailWhenPresent() {
        Project project = new Project(
                "p1", "P", 1_000L, 2_000L,
                "original.png", "plan.png", "image/png", 800, 600, "thumbnail.png",
                null, null, null, null, null, null, null,
                AnnotationDefaults.EMPTY_ANNOTATION, 0
        );
        Path thumbnail = tempDir.resolve("thumbnail.png");
        when(projects.findById("p1")).thenReturn(Optional.of(project));
        when(storage.resolve("p1", "thumbnail.png")).thenReturn(thumbnail);

        StoredFile file = service.thumbnailFile("p1");

        assertThat(file.path()).isEqualTo(thumbnail);
        assertThat(file.contentType()).isEqualTo("image/png");
    }

    @Test
    void thumbnailFileFallsBackToPlanWhenThumbnailIsMissing() {
        Project project = new Project(
                "p1", "P", 1_000L, 2_000L,
                "original.jpg", "plan.jpg", "image/jpeg", 800, 600, null,
                null, null, null, null, null, null, null,
                AnnotationDefaults.EMPTY_ANNOTATION, 0
        );
        Path original = tempDir.resolve("original.jpg");
        when(projects.findById("p1")).thenReturn(Optional.of(project));
        when(storage.resolve("p1", "original.jpg")).thenReturn(original);

        StoredFile file = service.thumbnailFile("p1");

        assertThat(file.path()).isEqualTo(original);
        assertThat(file.contentType()).isEqualTo("image/jpeg");
    }

    @Test
    void detailMapsFullCalibrationData() {
        Project project = new Project(
                "p1", "P", 1_000L, 2_000L,
                "original.png", "plan.png", "image/png", 800, 600, "thumbnail.png",
                "twoPoint", 10.0, 20.0, 110.0, 20.0, 2_000, 20.0,
                AnnotationDefaults.EMPTY_ANNOTATION, 5
        );
        when(projects.findById("p1")).thenReturn(Optional.of(project));

        ProjectDetailResponse response = service.detail("p1");

        assertThat(response.calibration()).isNotNull();
        assertThat(response.calibration().mode()).isEqualTo("twoPoint");
        assertThat(response.calibration().p1()).containsExactly(10.0, 20.0);
        assertThat(response.calibration().p2()).containsExactly(110.0, 20.0);
        assertThat(response.calibration().realLengthMm()).isEqualTo(2_000);
        assertThat(response.calibration().mmPerPx()).isEqualTo(20.0);
        assertThat(response.planUrl()).isEqualTo("/api/projects/p1/plan?v=2000");
        assertThat(response.thumbnailUrl()).isEqualTo("/api/projects/p1/thumbnail?v=2000");
        assertThat(response.revision()).isEqualTo(5);
    }

    @Test
    void detailOmitsPartialCalibrationData() {
        Project project = new Project(
                "p1", "P", 1_000L, 2_000L,
                "original.png", "plan.png", "image/png", 800, 600, "thumbnail.png",
                "twoPoint", 10.0, 20.0, null, 20.0, 2_000, 20.0,
                AnnotationDefaults.EMPTY_ANNOTATION, 0
        );
        when(projects.findById("p1")).thenReturn(Optional.of(project));

        assertThat(service.detail("p1").calibration()).isNull();
    }

    private static Project emptyProject() {
        return new Project(
                "p1", "Project", 1_000L, 2_000L,
                null, null, null, null, null, null,
                null, null, null, null, null, null, null,
                AnnotationDefaults.EMPTY_ANNOTATION, 0
        );
    }

    private static Project projectWithRevision(int revision) {
        return new Project(
                "p1", "Project", 1_000L, 2_000L,
                null, null, null, null, null, null,
                null, null, null, null, null, null, null,
                AnnotationDefaults.EMPTY_ANNOTATION, revision
        );
    }
}
