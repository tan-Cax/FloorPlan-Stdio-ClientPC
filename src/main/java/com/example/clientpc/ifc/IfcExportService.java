package com.example.clientpc.ifc;

import com.example.clientpc.ifc.IfcDocument;
import com.example.clientpc.ifc.IfcExportUseCase;
import com.example.clientpc.common.LocalApiException;
import com.example.clientpc.project.Project;
import com.example.clientpc.project.ProjectRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;

@Service
public class IfcExportService implements IfcExportUseCase {

    private static final Logger log = LoggerFactory.getLogger(IfcExportService.class);
    private static final String IFC_CONTENT_TYPE = "application/x-step";

    private final ProjectRepository projects;
    private final ObjectMapper objectMapper;

    public IfcExportService(ProjectRepository projects, ObjectMapper objectMapper) {
        this.projects = projects;
        this.objectMapper = objectMapper;
    }

    @Override
    public IfcDocument export(String projectId) {
        Project project = projects.findById(projectId)
                .orElseThrow(() -> LocalApiException.notFound("项目不存在"));

        String annotationJson = project.annotationJson();
        if (annotationJson == null || annotationJson.isBlank()) {
            throw LocalApiException.badRequest("标注数据为空，请先绘制墙体");
        }

        JsonNode annotation;
        try {
            annotation = objectMapper.readTree(annotationJson);
        } catch (Exception ex) {
            throw LocalApiException.badRequest("标注 JSON 格式不正确");
        }
        if (annotation == null || !annotation.isObject()) {
            throw LocalApiException.badRequest("标注数据必须是 JSON 对象");
        }

        String ifc = IfcModelBuilder.build(project.name(), project.id(), annotation);
        log.info("[IFC] export projectId={} name={} bytes={}",
                projectId, project.name(), ifc.length());
        return new IfcDocument(
                safeFileName(project.name()),
                IFC_CONTENT_TYPE,
                ifc.getBytes(StandardCharsets.UTF_8)
        );
    }

    private String safeFileName(String projectName) {
        String safe = projectName == null ? "" : projectName
                .replaceAll("[\\\\/:*?\"<>|\\r\\n]", "_")
                .trim();
        if (safe.isEmpty()) {
            safe = "FloorPlan";
        }
        return safe + ".ifc";
    }
}
