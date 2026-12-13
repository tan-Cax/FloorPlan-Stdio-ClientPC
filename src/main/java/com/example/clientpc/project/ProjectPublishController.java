package com.example.clientpc.project;

import com.example.clientpc.common.ApiResponse;
import com.example.clientpc.project.dto.PublishedProject;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/projects/{id}/publish")
public class ProjectPublishController {

    private final ProjectPublishService publishService;

    public ProjectPublishController(ProjectPublishService publishService) {
        this.publishService = publishService;
    }

    @PostMapping
    public ApiResponse<PublishedProject> publish(
            @PathVariable String id,
            @CookieValue(value = "FPS_SESSION", required = false) String token
    ) {
        return ApiResponse.ok("已发布到服务器", publishService.publish(id, token));
    }
}
