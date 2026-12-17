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
import jakarta.validation.Valid;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/projects")
public class ProjectController {

    private final ProjectUseCase projects;
    private final IfcExportUseCase ifcExport;

    public ProjectController(ProjectUseCase projects, IfcExportUseCase ifcExport) {
        this.projects = projects;
        this.ifcExport = ifcExport;
    }

    @GetMapping
    public ApiResponse<List<ProjectSummaryResponse>> list() {
        return ApiResponse.ok(projects.list());
    }

    @PostMapping
    public ResponseEntity<ApiResponse<ProjectDetailResponse>> create(
            @Valid @RequestBody CreateProjectRequest request
    ) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok("项目已创建", projects.create(request)));
    }

    @GetMapping("/{id}")
    public ApiResponse<ProjectDetailResponse> detail(@PathVariable String id) {
        return ApiResponse.ok(projects.detail(id));
    }

    @PatchMapping("/{id}")
    public ApiResponse<ProjectDetailResponse> rename(
            @PathVariable String id,
            @Valid @RequestBody RenameProjectRequest request
    ) {
        return ApiResponse.ok("已重命名", projects.rename(id, request));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable String id) {
        projects.delete(id);
        return ApiResponse.ok("项目已删除", null);
    }

    @PostMapping("/{id}/plan")
    public ApiResponse<ProjectDetailResponse> uploadPlan(
            @PathVariable String id,
            @RequestParam("file") MultipartFile file
    ) {
        return ApiResponse.ok("户型图已上传", projects.uploadPlan(id, file));
    }

    @GetMapping("/{id}/plan")
    public ResponseEntity<Resource> plan(@PathVariable String id) {
        return image(projects.planFile(id));
    }

    @GetMapping("/{id}/thumbnail")
    public ResponseEntity<Resource> thumbnail(@PathVariable String id) {
        return image(projects.thumbnailFile(id));
    }

    @PutMapping("/{id}/calibration")
    public ApiResponse<ProjectDetailResponse> calibrate(
            @PathVariable String id,
            @Valid @RequestBody CalibrationRequest request
    ) {
        return ApiResponse.ok("定标已保存", projects.saveCalibration(id, request));
    }

    @GetMapping("/{id}/annotation")
    public ResponseEntity<String> annotation(@PathVariable String id) {
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_JSON)
                .cacheControl(CacheControl.noCache())
                .body(projects.getAnnotation(id));
    }

    @PutMapping("/{id}/annotation")
    public ApiResponse<Map<String, Object>> saveAnnotation(
            @PathVariable String id,
            @RequestParam(required = false) String source,
            @RequestParam(required = false) String note,
            @RequestBody byte[] body
    ) {
        String annotationJson = new String(body, StandardCharsets.UTF_8);
        int revision = projects.saveAnnotation(id, annotationJson, source, note);
        return ApiResponse.ok("标注已保存", Map.of("revision", revision));
    }

    @GetMapping("/{id}/revisions")
    public ApiResponse<List<com.example.clientpc.project.dto.ProjectRevisionSummary>> revisions(
            @PathVariable String id
    ) {
        return ApiResponse.ok(projects.revisions(id));
    }

    @PostMapping("/{id}/revisions/{revisionId}/restore")
    public ApiResponse<ProjectDetailResponse> restoreRevision(
            @PathVariable String id,
            @PathVariable long revisionId
    ) {
        return ApiResponse.ok("已回滚到历史版本", projects.restoreRevision(id, revisionId));
    }

    @GetMapping("/{id}/ifc")
    public ResponseEntity<byte[]> exportIfc(@PathVariable String id) {
        IfcDocument document = ifcExport.export(id);
        ContentDisposition disposition = ContentDisposition.attachment()
                .filename(document.fileName(), StandardCharsets.UTF_8)
                .build();

        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(document.contentType()))
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .cacheControl(CacheControl.noStore())
                .body(document.content());
    }

    private ResponseEntity<Resource> image(StoredFile file) {
        Resource resource = new FileSystemResource(file.path());
        MediaType mediaType = MediaType.parseMediaType(file.contentType());
        return ResponseEntity.ok()
                .contentType(mediaType)
                .cacheControl(CacheControl.noCache())
                .body(resource);
    }
}
