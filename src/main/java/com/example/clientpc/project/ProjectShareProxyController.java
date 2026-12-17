package com.example.clientpc.project;

import com.example.clientpc.common.ApiResponse;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

import java.util.Map;

@RestController
@RequestMapping("/api/projects/{id}")
public class ProjectShareProxyController {

    private final ProjectShareProxyService proxy;

    public ProjectShareProxyController(ProjectShareProxyService proxy) {
        this.proxy = proxy;
    }

    @GetMapping("/share")
    public ApiResponse<JsonNode> shareStatus(
            @PathVariable String id,
            @CookieValue(value = "FPS_SESSION", required = false) String token
    ) {
        return ApiResponse.ok(proxy.statusShare(id, token));
    }

    @PostMapping("/share")
    public ApiResponse<JsonNode> createShare(
            @PathVariable String id,
            @RequestBody(required = false) JsonNode body,
            @CookieValue(value = "FPS_SESSION", required = false) String token
    ) {
        return ApiResponse.ok("分享链接已生成", proxy.createShare(id, token, body));
    }

    @DeleteMapping("/share")
    public ApiResponse<JsonNode> revokeShare(
            @PathVariable String id,
            @CookieValue(value = "FPS_SESSION", required = false) String token
    ) {
        return ApiResponse.ok("分享链接已撤销", proxy.revokeShare(id, token));
    }

    @GetMapping("/members")
    public ApiResponse<JsonNode> listMembers(
            @PathVariable String id,
            @CookieValue(value = "FPS_SESSION", required = false) String token
    ) {
        return ApiResponse.ok(proxy.listMembers(id, token));
    }

    @PostMapping("/members")
    public ApiResponse<JsonNode> addMember(
            @PathVariable String id,
            @RequestBody Map<String, Object> body,
            @CookieValue(value = "FPS_SESSION", required = false) String token
    ) {
        return ApiResponse.ok("已添加项目成员", proxy.addMember(id, token, body));
    }

    @PatchMapping("/members/{userId}")
    public ApiResponse<JsonNode> updateMemberRole(
            @PathVariable String id,
            @PathVariable long userId,
            @RequestBody Map<String, Object> body,
            @CookieValue(value = "FPS_SESSION", required = false) String token
    ) {
        return ApiResponse.ok("成员角色已更新", proxy.updateMemberRole(id, token, userId, body));
    }

    @DeleteMapping("/members/{userId}")
    public ApiResponse<Void> removeMember(
            @PathVariable String id,
            @PathVariable long userId,
            @CookieValue(value = "FPS_SESSION", required = false) String token
    ) {
        proxy.removeMember(id, token, userId);
        return ApiResponse.ok("成员已移除", null);
    }
}
