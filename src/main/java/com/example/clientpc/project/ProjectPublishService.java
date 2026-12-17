package com.example.clientpc.project;

import com.example.clientpc.common.ApiResponse;
import com.example.clientpc.common.LocalApiException;
import com.example.clientpc.project.dto.PublishedProject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;

@Service
public class ProjectPublishService {

    private static final Logger log = LoggerFactory.getLogger(ProjectPublishService.class);

    private final ProjectRepository projects;
    private final ProjectStorage storage;
    private final RestClient serviceRestClient;
    private final ObjectMapper objectMapper;

    public ProjectPublishService(
            ProjectRepository projects,
            ProjectStorage storage,
            RestClient serviceRestClient,
            ObjectMapper objectMapper
    ) {
        this.projects = projects;
        this.storage = storage;
        this.serviceRestClient = serviceRestClient;
        this.objectMapper = objectMapper;
    }

    public PublishedProject publish(String projectId, String token) {
        if (token == null || token.isBlank()) {
            throw LocalApiException.unauthorized("请先登录服务器账号");
        }

        Project project = projects.findById(projectId)
                .orElseThrow(() -> LocalApiException.notFound("项目不存在"));
        if (project.planFile() == null) {
            throw LocalApiException.badRequest("请先上传户型图再发布");
        }

        Path planPath = storage.resolve(projectId, project.planFile());
        MultiValueMap<String, Object> parts = new LinkedMultiValueMap<>();
        parts.add("clientProjectId", project.id());
        parts.add("name", project.name());
        parts.add("revision", project.revision());
        if (project.planWidth() != null) {
            parts.add("planWidth", project.planWidth());
        }
        if (project.planHeight() != null) {
            parts.add("planHeight", project.planHeight());
        }
        parts.add("plan", resourcePart(
                planPath,
                project.planContentType() == null ? MediaType.IMAGE_PNG_VALUE : project.planContentType()
        ));

        if (project.thumbnailFile() != null) {
            Path thumbnailPath = storage.resolve(projectId, project.thumbnailFile());
            parts.add("thumbnail", resourcePart(thumbnailPath, MediaType.IMAGE_PNG_VALUE));
        }

        String roomSummaryJson = roomSummaryJson(project);
        if (roomSummaryJson != null) {
            parts.add("roomSummaryJson", roomSummaryJson);
        }

        RenderArtifact renderArtifact = findRenderArtifact(projectId);
        if (renderArtifact != null) {
            parts.add("finalGlb", resourcePart(renderArtifact.file(), "model/gltf-binary"));
            parts.add("renderHash", renderArtifact.renderHash());
            parts.add("renderUpdatedAt", renderArtifact.generatedAt());
        }

        try {
            log.info("[ProjectPublish] publish-start projectId={} clientProjectId={} hasRender={}",
                    projectId, project.id(), renderArtifact != null);
            ApiResponse<PublishedProject> response = serviceRestClient.post()
                    .uri("/api/projects/sync")
                    .header(HttpHeaders.COOKIE, "FPS_SESSION=" + token)
                    .contentType(MediaType.MULTIPART_FORM_DATA)
                    .body(parts)
                    .retrieve()
                    .body(new ParameterizedTypeReference<ApiResponse<PublishedProject>>() {
                    });

            if (response == null || !response.success() || response.data() == null) {
                throw LocalApiException.badRequest(
                        response == null ? "服务器返回为空" : response.message()
                );
            }
            log.info("[ProjectPublish] publish-success projectId={} remoteId={}",
                    projectId, response.data().id());
            return response.data();
        } catch (LocalApiException ex) {
            throw ex;
        } catch (RestClientResponseException ex) {
            String message = serviceMessage(ex.getResponseBodyAsString());
            log.warn("[ProjectPublish] publish-rejected projectId={} status={} message={}",
                    projectId, ex.getStatusCode().value(), message);
            throw new LocalApiException(
                    HttpStatus.valueOf(ex.getStatusCode().value()),
                    message
            );
        } catch (ResourceAccessException ex) {
            log.error("[ProjectPublish] publish-unreachable projectId={}", projectId, ex);
            throw LocalApiException.serviceUnavailable(
                    "无法连接服务器，请先启动 service（默认 http://localhost:8080）"
            );
        } catch (Exception ex) {
            log.error("[ProjectPublish] publish-failed projectId={}", projectId, ex);
            throw LocalApiException.serviceUnavailable("发布项目失败，请检查服务器日志");
        }
    }

    private String roomSummaryJson(Project project) {
        String annotationJson = project.annotationJson();
        if (annotationJson == null || annotationJson.isBlank()) {
            return null;
        }
        try {
            JsonNode root = objectMapper.readTree(annotationJson);
            JsonNode rooms = root.path("rooms");
            java.util.List<java.util.Map<String, Object>> summary = new java.util.ArrayList<>();
            if (rooms.isArray()) {
                for (JsonNode room : rooms) {
                    if (room == null || !room.isObject()) {
                        continue;
                    }
                    java.util.Map<String, Object> item = new java.util.LinkedHashMap<>();
                    item.put("name", room.path("name").asText("未命名房间"));
                    item.put("source", room.path("source").asText("auto"));
                    item.put("areaM2", room.path("areaM2").asDouble(0));
                    item.put("perimeterMm", room.path("perimeterMm").asLong(0));
                    summary.add(item);
                }
            }
            return objectMapper.writeValueAsString(summary);
        } catch (Exception ex) {
            log.warn("[ProjectPublish] room-summary-skip projectId={} error={}", project.id(), ex.getMessage());
            return null;
        }
    }

    private RenderArtifact findRenderArtifact(String projectId) {
        try {
            Path dir = storage.projectDirectory(projectId);
            Path glbFile = dir.resolve("final.glb");
            if (!Files.isRegularFile(glbFile) || Files.size(glbFile) <= 0) {
                return null;
            }
            String renderHash = null;
            Long generatedAt = null;
            Path metaFile = dir.resolve("render.meta.json");
            if (Files.isRegularFile(metaFile)) {
                try {
                    JsonNode meta = objectMapper.readTree(Files.readString(metaFile, StandardCharsets.UTF_8));
                    String hash = meta.path("renderHash").asText("");
                    if (!hash.isBlank()) {
                        renderHash = hash.trim();
                    }
                    if (meta.hasNonNull("generatedAt") && meta.path("generatedAt").canConvertToLong()) {
                        generatedAt = meta.path("generatedAt").asLong();
                    }
                } catch (Exception ex) {
                    log.warn("[ProjectPublish] render-meta-unreadable projectId={} error={}", projectId, ex.getMessage());
                }
            }
            if (renderHash == null) {
                renderHash = sha256(glbFile);
            }
            if (generatedAt == null) {
                generatedAt = Files.getLastModifiedTime(glbFile).toMillis();
            }
            return new RenderArtifact(glbFile, renderHash, generatedAt);
        } catch (IOException ex) {
            log.warn("[ProjectPublish] render-artifact-skip projectId={} error={}", projectId, ex.getMessage());
            return null;
        }
    }

    private static String sha256(Path file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream in = Files.newInputStream(file)) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = in.read(buffer)) > 0) {
                    digest.update(buffer, 0, read);
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 not available", ex);
        }
    }

    private record RenderArtifact(Path file, String renderHash, long generatedAt) {
    }

    private HttpEntity<FileSystemResource> resourcePart(Path path, String contentType) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType(contentType));
        return new HttpEntity<>(new FileSystemResource(path), headers);
    }

    private String serviceMessage(String body) {
        if (body == null || body.isBlank()) {
            return "服务器拒绝了发布请求";
        }
        try {
            JsonNode root = objectMapper.readTree(body);
            String message = root.path("message").asText("");
            return message.isBlank() ? "服务器拒绝了发布请求" : message;
        } catch (Exception ex) {
            return "服务器拒绝了发布请求";
        }
    }
}
