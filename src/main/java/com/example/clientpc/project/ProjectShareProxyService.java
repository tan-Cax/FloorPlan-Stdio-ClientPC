package com.example.clientpc.project;

import com.example.clientpc.common.ApiResponse;
import com.example.clientpc.common.LocalApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.Map;

@Service
public class ProjectShareProxyService {

    private static final Logger log = LoggerFactory.getLogger(ProjectShareProxyService.class);

    private final ProjectRepository projects;
    private final RestClient serviceRestClient;
    private final ObjectMapper objectMapper;
    private final String serviceBaseUrl;

    public ProjectShareProxyService(
            ProjectRepository projects,
            RestClient serviceRestClient,
            ObjectMapper objectMapper,
            @Value("${app.service.base-url:http://localhost:8080}") String serviceBaseUrl
    ) {
        this.projects = projects;
        this.serviceRestClient = serviceRestClient;
        this.objectMapper = objectMapper;
        this.serviceBaseUrl = serviceBaseUrl == null ? "" : serviceBaseUrl.replaceAll("/+$", "");
    }

    public JsonNode statusShare(String projectId, String token) {
        return call(projectId, token, HttpMethod.GET, "/share", null);
    }

    public JsonNode createShare(String projectId, String token, Object body) {
        JsonNode data = call(projectId, token, HttpMethod.POST, "/share", body == null ? Map.of() : body);
        if (data != null && data.isObject()) {
            Map<String, Object> enriched = new LinkedHashMap<>();
            enriched.put("token", data.path("token").asText(""));
            enriched.put("sharePath", data.path("sharePath").asText(""));
            enriched.put("shareUrl", serviceBaseUrl + data.path("sharePath").asText(""));
            enriched.put("expiresAt", data.hasNonNull("expiresAt") ? data.path("expiresAt").asLong() : null);
            enriched.put("createdAt", data.path("createdAt").asLong(0));
            enriched.put("expiresInHours", data.hasNonNull("expiresInHours") ? data.path("expiresInHours").asInt() : null);
            return objectMapper.valueToTree(enriched);
        }
        return data;
    }

    public JsonNode revokeShare(String projectId, String token) {
        return call(projectId, token, HttpMethod.DELETE, "/share", null);
    }

    public JsonNode listMembers(String projectId, String token) {
        return call(projectId, token, HttpMethod.GET, "/members", null);
    }

    public JsonNode addMember(String projectId, String token, Object body) {
        return call(projectId, token, HttpMethod.POST, "/members", body);
    }

    public JsonNode updateMemberRole(String projectId, String token, long userId, Object body) {
        return call(projectId, token, HttpMethod.PATCH, "/members/" + userId, body);
    }

    public void removeMember(String projectId, String token, long userId) {
        call(projectId, token, HttpMethod.DELETE, "/members/" + userId, null);
    }

    private JsonNode call(String projectId, String token, HttpMethod method, String suffix, Object body) {
        if (token == null || token.isBlank()) {
            throw LocalApiException.unauthorized("请先登录服务器账号");
        }
        if (projects.findById(projectId).isEmpty()) {
            throw LocalApiException.notFound("项目不存在");
        }
        try {
            RestClient.RequestBodySpec spec = serviceRestClient.method(method)
                    .uri("/api/projects/by-client/" + projectId + suffix)
                    .header(HttpHeaders.COOKIE, "FPS_SESSION=" + token);
            RestClient.RequestBodySpec requestSpec;
            if (body != null) {
                requestSpec = spec.contentType(MediaType.APPLICATION_JSON);
                requestSpec.body(body);
            }
            ApiResponse<JsonNode> response = spec.retrieve()
                    .body(new ParameterizedTypeReference<ApiResponse<JsonNode>>() {
                    });
            if (response == null || !response.success()) {
                throw new LocalApiException(
                        HttpStatus.BAD_GATEWAY,
                        response == null ? "服务器未返回结果" : response.message()
                );
            }
            return response.data();
        } catch (LocalApiException ex) {
            throw ex;
        } catch (RestClientResponseException ex) {
            String message = serviceMessage(ex.getResponseBodyAsString());
            throw new LocalApiException(HttpStatus.valueOf(ex.getStatusCode().value()), message);
        } catch (ResourceAccessException ex) {
            log.warn("[ProjectShareProxy] service-unreachable projectId={}", projectId);
            throw LocalApiException.serviceUnavailable("无法连接服务器，请先启动 service（默认 http://localhost:8080）");
        } catch (Exception ex) {
            log.error("[ProjectShareProxy] request-failed projectId={} path={}", projectId, suffix, ex);
            throw LocalApiException.serviceUnavailable("服务器请求失败，请检查服务器日志");
        }
    }

    private String serviceMessage(String body) {
        if (body == null || body.isBlank()) {
            return "服务器拒绝了请求";
        }
        try {
            JsonNode root = objectMapper.readTree(body);
            String message = root.path("message").asText("");
            return message.isBlank() ? "服务器拒绝了请求" : message;
        } catch (Exception ex) {
            return "服务器拒绝了请求";
        }
    }
}
