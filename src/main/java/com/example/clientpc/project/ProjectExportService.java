package com.example.clientpc.project;

import com.example.clientpc.common.LocalApiException;
import com.example.clientpc.project.dto.CalibrationRequest;
import com.example.clientpc.project.dto.CalibrationResponse;
import com.example.clientpc.project.dto.ProjectDetailResponse;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

@Service
public class ProjectExportService {

    private final ProjectUseCase projects;
    private final ObjectMapper objectMapper;

    public ProjectExportService(ProjectUseCase projects, ObjectMapper objectMapper) {
        this.projects = projects;
        this.objectMapper = objectMapper;
    }

    public byte[] exportJson(String projectId) {
        ProjectDetailResponse detail = projects.detail(projectId);
        Map<String, Object> document = new LinkedHashMap<>();
        document.put("format", "floorplan-annotation");
        document.put("version", 1);
        document.put("exportedAt", System.currentTimeMillis());
        Map<String, Object> project = new LinkedHashMap<>();
        project.put("id", detail.id());
        project.put("name", detail.name());
        document.put("project", project);

        CalibrationResponse calibration = detail.calibration();
        if (calibration == null) {
            document.put("calibration", null);
        } else {
            Map<String, Object> cal = new LinkedHashMap<>();
            cal.put("mode", calibration.mode());
            cal.put("p1", calibration.p1());
            cal.put("p2", calibration.p2());
            cal.put("realLengthMm", calibration.realLengthMm());
            cal.put("mmPerPx", calibration.mmPerPx());
            document.put("calibration", cal);
        }

        try {
            String annotation = projects.getAnnotation(projectId);
            JsonNode annotationNode = objectMapper.readTree(
                    annotation == null || annotation.isBlank() ? "{\"nodes\":[],\"walls\":[],\"openings\":[]}" : annotation
            );
            document.put("annotation", annotationNode);
            return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(document);
        } catch (LocalApiException ex) {
            throw ex;
        } catch (Exception ex) {
            throw LocalApiException.badRequest("导出标注 JSON 失败：" + ex.getMessage());
        }
    }

    public int importJson(String projectId, byte[] body) {
        if (body == null || body.length == 0) {
            throw LocalApiException.badRequest("导入文件不能为空");
        }
        if (body.length > 5_000_000) {
            throw LocalApiException.payloadTooLarge("导入文件过大（最多 5MB）");
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(new String(body, StandardCharsets.UTF_8));
        } catch (Exception ex) {
            throw LocalApiException.badRequest("导入文件不是合法的 JSON");
        }
        if (root == null || !root.isObject()) {
            throw LocalApiException.badRequest("导入 JSON 必须是对象");
        }

        JsonNode annotationNode = root.path("annotation");
        if (!annotationNode.isObject()) {
            annotationNode = root;
        }
        if (!annotationNode.path("nodes").isArray()
                || !annotationNode.path("walls").isArray()
                || !annotationNode.path("openings").isArray()) {
            throw LocalApiException.badRequest("导入 JSON 缺少 nodes / walls / openings 数组");
        }

        JsonNode calibration = root.path("calibration");
        if (calibration.isObject()
                && calibration.path("p1").isArray()
                && calibration.path("p2").isArray()
                && calibration.path("realLengthMm").isNumber()) {
            double[] p1 = readPoint(calibration.path("p1"));
            double[] p2 = readPoint(calibration.path("p2"));
            if (p1 != null && p2 != null) {
                String mode = calibration.path("mode").asText("twoPoint");
                if (!"twoPoint".equals(mode)) {
                    mode = "twoPoint";
                }
                int realLengthMm = calibration.path("realLengthMm").asInt(0);
                if (realLengthMm > 0) {
                    projects.saveCalibration(projectId, new CalibrationRequest(mode, p1, p2, realLengthMm));
                }
            }
        }

        try {
            String annotationJson = objectMapper.writeValueAsString(annotationNode);
            return projects.saveAnnotation(projectId, annotationJson, "import", "导入标注 JSON");
        } catch (LocalApiException ex) {
            throw ex;
        } catch (Exception ex) {
            throw LocalApiException.badRequest("保存导入标注失败：" + ex.getMessage());
        }
    }

    private static double[] readPoint(JsonNode node) {
        if (node == null || !node.isArray() || node.size() != 2) {
            return null;
        }
        JsonNode x = node.get(0);
        JsonNode y = node.get(1);
        if (x == null || y == null || !x.isNumber() || !y.isNumber()) {
            return null;
        }
        return new double[]{x.asDouble(), y.asDouble()};
    }
}
