package com.example.clientpc.render;

import com.example.clientpc.common.ApiResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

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
}
