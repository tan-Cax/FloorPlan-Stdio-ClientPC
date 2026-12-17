package com.example.clientpc.render;

import com.example.clientpc.common.ApiResponse;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;

@RestController
@RequestMapping("/api/projects/{id}/render")
public class RenderExportController {

    private final RenderExportService renderExportService;

    public RenderExportController(RenderExportService renderExportService) {
        this.renderExportService = renderExportService;
    }

    @GetMapping("/status")
    public ApiResponse<RenderStatus> status(@PathVariable String id) {
        return ApiResponse.ok(renderExportService.status(id));
    }

    @PostMapping("/export")
    public ApiResponse<RenderStatus> exportGlb(@PathVariable String id) {
        return ApiResponse.ok("3D 效果已生成", renderExportService.exportGlb(id));
    }

    @GetMapping("/glb")
    public ResponseEntity<Resource> downloadGlb(@PathVariable String id) {
        RenderExportService.RenderDownload download = renderExportService.downloadGlb(id);
        ContentDisposition disposition = ContentDisposition.attachment()
                .filename(download.fileName(), StandardCharsets.UTF_8)
                .build();
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("model/gltf-binary"))
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .cacheControl(CacheControl.noStore())
                .body(new FileSystemResource(download.path()));
    }
}
