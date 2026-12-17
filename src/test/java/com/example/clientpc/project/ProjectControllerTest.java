package com.example.clientpc.project;

import com.example.clientpc.ifc.IfcDocument;
import com.example.clientpc.ifc.IfcExportUseCase;
import com.example.clientpc.project.dto.CalibrationRequest;
import com.example.clientpc.project.dto.CreateProjectRequest;
import com.example.clientpc.project.dto.ProjectDetailResponse;
import com.example.clientpc.project.dto.ProjectSummaryResponse;
import com.example.clientpc.project.ProjectUseCase;
import com.example.clientpc.project.dto.RenameProjectRequest;
import com.example.clientpc.project.dto.StoredFile;
import com.example.clientpc.common.ApiResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockMultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ProjectControllerTest {

    @TempDir
    Path tempDir;

    private ProjectUseCase projects;
    private IfcExportUseCase ifcExport;
    private ProjectController controller;

    @BeforeEach
    void setUp() {
        projects = mock(ProjectUseCase.class);
        ifcExport = mock(IfcExportUseCase.class);
        controller = new ProjectController(projects, ifcExport);
    }

    @Test
    void listWrapsProjectSummaries() {
        ProjectSummaryResponse summary = new ProjectSummaryResponse(
                "p1", "Project", 1_000L, 2_000L, "/thumb", 800, 600, true, false
        );
        when(projects.list()).thenReturn(List.of(summary));

        ApiResponse<List<ProjectSummaryResponse>> response = controller.list();

        assertThat(response.success()).isTrue();
        assertThat(response.data()).containsExactly(summary);
    }

    @Test
    void createReturnsCreatedStatusAndMessage() {
        ProjectDetailResponse detail = detail("p1");
        when(projects.create(new CreateProjectRequest("Project"))).thenReturn(detail);

        ResponseEntity<ApiResponse<ProjectDetailResponse>> response =
                controller.create(new CreateProjectRequest("Project"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getBody().message()).isEqualTo("项目已创建");
        assertThat(response.getBody().data()).isSameAs(detail);
    }

    @Test
    void detailWrapsProject() {
        ProjectDetailResponse detail = detail("p1");
        when(projects.detail("p1")).thenReturn(detail);

        ApiResponse<ProjectDetailResponse> response = controller.detail("p1");

        assertThat(response.data()).isSameAs(detail);
    }

    @Test
    void renameReturnsUpdatedProject() {
        ProjectDetailResponse detail = detail("p1");
        RenameProjectRequest request = new RenameProjectRequest("New Name");
        when(projects.rename("p1", request)).thenReturn(detail);

        ApiResponse<ProjectDetailResponse> response = controller.rename("p1", request);

        assertThat(response.message()).isEqualTo("已重命名");
        assertThat(response.data()).isSameAs(detail);
    }

    @Test
    void deleteDelegatesAndReturnsSuccess() {
        ApiResponse<Void> response = controller.delete("p1");

        assertThat(response.success()).isTrue();
        assertThat(response.message()).isEqualTo("项目已删除");
        verify(projects).delete("p1");
    }

    @Test
    void uploadPlanDelegatesAndReturnsMessage() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "plan.png", "image/png", new byte[]{1, 2, 3}
        );
        ProjectDetailResponse detail = detail("p1");
        when(projects.uploadPlan("p1", file)).thenReturn(detail);

        ApiResponse<ProjectDetailResponse> response = controller.uploadPlan("p1", file);

        assertThat(response.message()).isEqualTo("户型图已上传");
        assertThat(response.data()).isSameAs(detail);
    }

    @Test
    void planServesFileWithStoredContentType() throws IOException {
        Path path = tempDir.resolve("original.png");
        byte[] bytes = new byte[]{10, 20, 30, 40};
        Files.write(path, bytes);
        when(projects.planFile("p1")).thenReturn(new StoredFile(path, "image/png"));

        ResponseEntity<Resource> response = controller.plan("p1");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.IMAGE_PNG);
        assertThat(response.getHeaders().getCacheControl()).contains("no-cache");
        assertThat(response.getBody().getInputStream().readAllBytes()).isEqualTo(bytes);
    }

    @Test
    void thumbnailServesFileWithStoredContentType() throws IOException {
        Path path = tempDir.resolve("thumbnail.png");
        Files.write(path, new byte[]{1, 1, 1});
        when(projects.thumbnailFile("p1")).thenReturn(new StoredFile(path, "image/png"));

        ResponseEntity<Resource> response = controller.thumbnail("p1");

        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.IMAGE_PNG);
        assertThat(response.getBody().exists()).isTrue();
    }

    @Test
    void annotationReturnsRawJsonWithoutCaching() {
        String json = "{\"nodes\":[],\"walls\":[],\"openings\":[]}";
        when(projects.getAnnotation("p1")).thenReturn(json);

        ResponseEntity<String> response = controller.annotation("p1");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
        assertThat(response.getHeaders().getCacheControl()).contains("no-cache");
        assertThat(response.getBody()).isEqualTo(json);
    }

    @Test
    void saveAnnotationDecodesUtf8BodyAndReturnsRevision() {
        String json = "{\"nodes\":[],\"walls\":[],\"openings\":[]}";
        byte[] body = json.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        when(projects.saveAnnotation("p1", json, null, null)).thenReturn(7);

        ApiResponse<Map<String, Object>> response = controller.saveAnnotation("p1", null, null, body);

        assertThat(response.message()).isEqualTo("标注已保存");
        assertThat(response.data()).containsEntry("revision", 7);
    }

    @Test
    void exportIfcReturnsAttachmentWithGeneratedContent() {
        byte[] content = "ISO-10303-21;".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        when(ifcExport.export("p1")).thenReturn(
                new IfcDocument("测试项目.ifc", "application/x-step", content)
        );

        ResponseEntity<byte[]> response = controller.exportIfc("p1");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().getContentType())
                .isEqualTo(MediaType.parseMediaType("application/x-step"));
        assertThat(response.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION))
                .contains("attachment")
                .contains("filename*=UTF-8''");
        assertThat(response.getBody()).isEqualTo(content);
    }

    @Test
    void calibrateDelegatesAndReturnsMessage() {
        CalibrationRequest request = new CalibrationRequest(
                "twoPoint", new double[]{0, 0}, new double[]{10, 0}, 1_000
        );
        ProjectDetailResponse detail = detail("p1");
        when(projects.saveCalibration("p1", request)).thenReturn(detail);

        ApiResponse<ProjectDetailResponse> response = controller.calibrate("p1", request);

        assertThat(response.message()).isEqualTo("定标已保存");
        assertThat(response.data()).isSameAs(detail);
    }

    private static ProjectDetailResponse detail(String id) {
        return new ProjectDetailResponse(
                id, "Project", 1_000L, 2_000L,
                null, null, null, null, false, null, 0
        );
    }
}
