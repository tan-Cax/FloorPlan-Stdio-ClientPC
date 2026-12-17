package com.example.clientpc.project;

import com.example.clientpc.common.LocalApiException;
import com.example.clientpc.project.dto.CalibrationRequest;
import com.example.clientpc.project.dto.CalibrationResponse;
import com.example.clientpc.project.dto.ProjectDetailResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ProjectExportServiceTest {

    private ProjectUseCase projects;
    private ProjectExportService service;
    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        projects = mock(ProjectUseCase.class);
        objectMapper = new ObjectMapper();
        service = new ProjectExportService(projects, objectMapper);
    }

    @Test
    void exportJsonContainsProjectCalibrationAndAnnotation() throws Exception {
        when(projects.detail("p1")).thenReturn(new ProjectDetailResponse(
                "p1", "我的家", 100L, 200L, "/plan", "/thumb", 800, 600, true,
                new CalibrationResponse("twoPoint", new double[]{0, 0}, new double[]{100, 0}, 2000, 20.0),
                3));
        when(projects.getAnnotation("p1")).thenReturn(
                "{\"nodes\":[{\"id\":\"n1\",\"x\":0,\"y\":0}],\"walls\":[],\"openings\":[],\"rooms\":[]}");

        byte[] bytes = service.exportJson("p1");

        JsonNode root = objectMapper.readTree(bytes);
        assertThat(root.path("format").asText()).isEqualTo("floorplan-annotation");
        assertThat(root.path("version").asInt()).isEqualTo(1);
        assertThat(root.path("project").path("name").asText()).isEqualTo("我的家");
        assertThat(root.path("calibration").path("realLengthMm").asInt()).isEqualTo(2000);
        assertThat(root.path("calibration").path("mmPerPx").asDouble()).isEqualTo(20.0);
        assertThat(root.path("annotation").path("nodes").size()).isEqualTo(1);
    }

    @Test
    void importJsonRestoresCalibrationAndSavesAnnotationWithImportSource() {
        String body = """
                {
                  "format": "floorplan-annotation",
                  "calibration": {"mode": "twoPoint", "p1": [10, 20], "p2": [110, 20], "realLengthMm": 3000},
                  "annotation": {"nodes": [{"id": "n1", "x": 0, "y": 0}], "walls": [], "openings": [], "rooms": []}
                }
                """;
        when(projects.saveAnnotation(eq("p1"), anyString(), eq("import"), eq("导入标注 JSON"))).thenReturn(9);

        int revision = service.importJson("p1", body.getBytes(StandardCharsets.UTF_8));

        assertThat(revision).isEqualTo(9);
        ArgumentCaptor<CalibrationRequest> calCaptor = ArgumentCaptor.forClass(CalibrationRequest.class);
        verify(projects).saveCalibration(eq("p1"), calCaptor.capture());
        assertThat(calCaptor.getValue().realLengthMm()).isEqualTo(3000);
        assertThat(calCaptor.getValue().p1()).containsExactly(10.0, 20.0);
        ArgumentCaptor<String> annotationCaptor = ArgumentCaptor.forClass(String.class);
        verify(projects).saveAnnotation(eq("p1"), annotationCaptor.capture(), eq("import"), eq("导入标注 JSON"));
        assertThat(annotationCaptor.getValue()).contains("\"n1\"");
    }

    @Test
    void importJsonAcceptsRawAnnotationWithoutCalibration() {
        String body = "{\"nodes\":[],\"walls\":[{\"id\":\"w1\"}],\"openings\":[]}";
        when(projects.saveAnnotation(eq("p1"), anyString(), eq("import"), eq("导入标注 JSON"))).thenReturn(2);

        int revision = service.importJson("p1", body.getBytes(StandardCharsets.UTF_8));

        assertThat(revision).isEqualTo(2);
        verify(projects, never()).saveCalibration(eq("p1"), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void importJsonRejectsInvalidPayloads() {
        assertThatThrownBy(() -> service.importJson("p1", new byte[0]))
                .isInstanceOf(LocalApiException.class)
                .hasMessageContaining("不能为空");
        assertThatThrownBy(() -> service.importJson("p1", "not-json".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(LocalApiException.class)
                .hasMessageContaining("合法");
        assertThatThrownBy(() -> service.importJson("p1", "{\"nodes\":[]}".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(LocalApiException.class)
                .hasMessageContaining("nodes");
    }
}
