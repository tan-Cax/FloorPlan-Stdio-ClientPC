package com.example.clientpc.project;

import com.example.clientpc.common.ApiResponse;
import com.example.clientpc.project.dto.ProjectDetailResponse;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Map;

@RestController
public class ProjectDataController {

    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter
            .ofPattern("yyyyMMdd-HHmmss")
            .withZone(ZoneId.systemDefault());

    private final ProjectUseCase projects;
    private final ProjectExportService exportService;

    public ProjectDataController(ProjectUseCase projects, ProjectExportService exportService) {
        this.projects = projects;
        this.exportService = exportService;
    }

    @GetMapping("/api/projects/{id}/export/json")
    public ResponseEntity<byte[]> exportJson(@PathVariable String id) {
        ProjectDetailResponse detail = projects.detail(id);
        byte[] body = exportService.exportJson(id);
        String fileName = safeName(detail.name()) + "_annotations_" + FILE_TIME.format(Instant.now()) + ".json";
        ContentDisposition disposition = ContentDisposition.attachment()
                .filename(fileName, StandardCharsets.UTF_8)
                .build();
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .cacheControl(CacheControl.noStore())
                .body(body);
    }

    @PostMapping("/api/projects/{id}/import/json")
    public ApiResponse<Map<String, Object>> importJson(@PathVariable String id, @RequestBody byte[] body) {
        int revision = exportService.importJson(id, body);
        return ApiResponse.ok("已导入标注 JSON", Map.of("revision", revision));
    }

    static String safeName(String name) {
        String value = name == null ? "" : name.trim().replaceAll("[\\\\/:*?\"<>|\\s]+", "_");
        if (value.isBlank()) {
            value = "FloorPlan";
        }
        return value.length() <= 60 ? value : value.substring(0, 60);
    }
}
