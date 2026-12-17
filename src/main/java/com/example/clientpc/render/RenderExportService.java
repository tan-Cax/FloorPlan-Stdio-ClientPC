package com.example.clientpc.render;

import com.example.clientpc.common.LocalApiException;
import com.example.clientpc.project.Project;
import com.example.clientpc.project.ProjectRepository;
import com.example.clientpc.project.ProjectStorage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

@Service
public class RenderExportService {

    private static final Logger log = LoggerFactory.getLogger(RenderExportService.class);

    private final ProjectRepository projects;
    private final ProjectStorage storage;
    private final ObjectMapper objectMapper;
    private final String nodePath;
    private final Path sidecarDir;
    private final Path pascalHome;
    private final String runtimePath;
    private final long timeoutSeconds;
    private final Set<String> exportingProjects = ConcurrentHashMap.newKeySet();

    public RenderExportService(
            ProjectRepository projects,
            ProjectStorage storage,
            ObjectMapper objectMapper,
            @Value("${app.pascal.node-path:node}") String nodePath,
            @Value("${app.pascal.sidecar-dir:./pascal-sidecar}") String sidecarDir,
            @Value("${app.pascal.home:./data/pascal}") String pascalHome,
            @Value("${app.pascal.runtime-path:}") String runtimePath,
            @Value("${app.render.timeout-seconds:240}") long timeoutSeconds
    ) {
        this.projects = projects;
        this.storage = storage;
        this.objectMapper = objectMapper;
        this.nodePath = nodePath;
        this.sidecarDir = Paths.get(sidecarDir).toAbsolutePath().normalize();
        this.pascalHome = Paths.get(pascalHome).toAbsolutePath().normalize();
        this.runtimePath = runtimePath == null ? "" : runtimePath.trim();
        this.timeoutSeconds = Math.max(60, timeoutSeconds);
    }

    public RenderStatus status(String projectId) {
        requireProject(projectId);
        Path projectDir = storage.projectDirectory(projectId);
        return readStatus(projectDir);
    }

    public RenderDownload downloadGlb(String projectId) {
        Project project = projects.findById(projectId)
                .orElseThrow(() -> LocalApiException.notFound("项目不存在"));
        Path glbFile = storage.projectDirectory(projectId).resolve("final.glb");
        if (!Files.isRegularFile(glbFile)) {
            throw LocalApiException.notFound("尚未生成 3D 效果，请先生成 3D 效果");
        }
        try {
            long generatedAt = Files.getLastModifiedTime(glbFile).toMillis();
            Path metaFile = storage.projectDirectory(projectId).resolve("render.meta.json");
            if (Files.isRegularFile(metaFile)) {
                try {
                    JsonNode meta = objectMapper.readTree(Files.readString(metaFile, StandardCharsets.UTF_8));
                    if (meta.hasNonNull("generatedAt") && meta.path("generatedAt").canConvertToLong()) {
                        generatedAt = meta.path("generatedAt").asLong();
                    }
                } catch (Exception ignored) {
                    // 使用文件时间兜底
                }
            }
            String time = java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
                    .withZone(java.time.ZoneId.systemDefault())
                    .format(java.time.Instant.ofEpochMilli(generatedAt));
            String safeName = (project.name() == null ? "FloorPlan" : project.name())
                    .trim()
                    .replaceAll("[\\\\/:*?\"<>|\\s]+", "_");
            if (safeName.isBlank()) {
                safeName = "FloorPlan";
            }
            if (safeName.length() > 60) {
                safeName = safeName.substring(0, 60);
            }
            return new RenderDownload(glbFile, safeName + "_render_" + time + ".glb");
        } catch (IOException ex) {
            throw LocalApiException.notFound("尚未生成 3D 效果，请先生成 3D 效果");
        }
    }

    public record RenderDownload(Path path, String fileName) {
    }

    public RenderStatus exportGlb(String projectId) {
        requireProject(projectId);
        Path projectDir = storage.projectDirectory(projectId);
        Path pascalStateFile = projectDir.resolve("pascal.project.json");
        if (!Files.isRegularFile(pascalStateFile)) {
            throw LocalApiException.badRequest("请先打开一次「Pascal 灰模」或「渲染效果」创建 Pascal 项目，再生成 3D 效果");
        }

        if (!exportingProjects.add(projectId)) {
            throw new LocalApiException(HttpStatus.CONFLICT, "正在生成 3D 效果，请稍候");
        }

        try {
            List<String> command = new ArrayList<>();
            command.add(nodePath);
            command.add(sidecarDir.resolve("src").resolve("export-glb.mjs").toString());
            command.add("--project-dir");
            command.add(projectDir.toString());
            command.add("--pascal-home");
            command.add(pascalHome.toString());
            command.add("--timeout-seconds");
            command.add(Long.toString(timeoutSeconds));
            if (!runtimePath.isEmpty()) {
                command.add("--runtime");
                command.add(runtimePath);
            }

            ProcessBuilder builder = new ProcessBuilder(command);
            builder.directory(sidecarDir.toFile());
            builder.environment().put("PASCAL_SIDECAR", "1");

            log.info("[RenderExport] export-start projectId={}", projectId);
            Process process;
            try {
                process = builder.start();
            } catch (IOException ex) {
                throw new LocalApiException(
                        HttpStatus.SERVICE_UNAVAILABLE,
                        "无法启动 GLB 导出，请确认 Node 与 Pascal sidecar 已安装"
                );
            }

            CompletableFuture<String> stdout = readAsync(process.getInputStream());
            CompletableFuture<String> stderr = readAsync(process.getErrorStream());

            boolean finished;
            try {
                finished = process.waitFor(timeoutSeconds + 30, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                process.destroyForcibly();
                throw new LocalApiException(HttpStatus.INTERNAL_SERVER_ERROR, "GLB 导出被中断");
            }
            if (!finished) {
                process.destroyForcibly();
                throw new LocalApiException(HttpStatus.GATEWAY_TIMEOUT, "生成 3D 效果超时，请稍后重试");
            }

            String output = stdout.join().trim();
            String errorOutput = stderr.join().trim();
            JsonNode root = parseLastJsonLine(output);

            if (root != null && root.has("success") && !root.path("success").asBoolean(false)) {
                String message = root.path("message").asText("生成 3D 效果失败");
                log.warn("[RenderExport] export-rejected projectId={} message={}", projectId, message);
                throw LocalApiException.badRequest(message);
            }
            if (root == null || !root.path("success").asBoolean(false)) {
                log.error("[RenderExport] export-failed projectId={} stderr={}", projectId, tail(errorOutput));
                String message = root != null && !root.path("message").asText("").isBlank()
                        ? root.path("message").asText()
                        : "生成 3D 效果失败：" + tail(errorOutput);
                throw new LocalApiException(HttpStatus.INTERNAL_SERVER_ERROR, message);
            }

            RenderStatus status = readStatus(projectDir);
            if (!status.available()) {
                throw new LocalApiException(HttpStatus.INTERNAL_SERVER_ERROR, "GLB 导出完成但未找到渲染文件");
            }
            log.info("[RenderExport] export-success projectId={} bytes={} hash={}",
                    projectId, status.bytes(), status.renderHash());
            return status;
        } finally {
            exportingProjects.remove(projectId);
        }
    }

    private void requireProject(String projectId) {
        if (projects.findById(projectId).isEmpty()) {
            throw LocalApiException.notFound("项目不存在");
        }
    }

    private RenderStatus readStatus(Path projectDir) {
        Path pascalStateFile = projectDir.resolve("pascal.project.json");
        String currentPascalProjectId = readPascalProjectId(pascalStateFile);
        long sceneModifiedAt = readSceneModifiedAt(pascalStateFile);
        Path glbFile = projectDir.resolve("final.glb");
        Path metaFile = projectDir.resolve("render.meta.json");
        boolean metaStale = false;

        String renderHash = null;
        Long bytes = null;
        Long generatedAt = null;
        String metaPascalProjectId = null;

        if (Files.isRegularFile(metaFile)) {
            try {
                JsonNode meta = objectMapper.readTree(Files.readString(metaFile, StandardCharsets.UTF_8));
                renderHash = blankToNull(meta.path("renderHash").asText(null));
                if (meta.hasNonNull("bytes") && meta.path("bytes").canConvertToLong()) {
                    bytes = meta.path("bytes").asLong();
                }
                if (meta.hasNonNull("generatedAt") && meta.path("generatedAt").canConvertToLong()) {
                    generatedAt = meta.path("generatedAt").asLong();
                }
                metaPascalProjectId = blankToNull(meta.path("pascalProjectId").asText(null));
                if (currentPascalProjectId != null && metaPascalProjectId != null
                        && !currentPascalProjectId.equals(metaPascalProjectId)) {
                    metaStale = true;
                }
            } catch (Exception ex) {
                log.warn("[RenderExport] render-meta-invalid projectDir={} error={}", projectDir, ex.getMessage());
            }
        }

        if (!Files.isRegularFile(glbFile)) {
            return RenderStatus.unavailable(currentPascalProjectId, metaStale);
        }

        try {
            long fileBytes = Files.size(glbFile);
            if (fileBytes <= 0) {
                return RenderStatus.unavailable(currentPascalProjectId, metaStale);
            }
            if (bytes == null) {
                bytes = fileBytes;
            }
            if (renderHash == null) {
                renderHash = sha256(glbFile);
            }
            if (generatedAt == null) {
                generatedAt = Files.getLastModifiedTime(glbFile).toMillis();
            }
            if (sceneModifiedAt > 0 && generatedAt < sceneModifiedAt) {
                metaStale = true;
            }
            return new RenderStatus(
                    true,
                    renderHash,
                    bytes,
                    generatedAt,
                    metaPascalProjectId != null ? metaPascalProjectId : currentPascalProjectId,
                    metaStale
            );
        } catch (IOException ex) {
            log.warn("[RenderExport] render-status-read-failed projectDir={} error={}", projectDir, ex.getMessage());
            return RenderStatus.unavailable(currentPascalProjectId, metaStale);
        }
    }

    private String readPascalProjectId(Path stateFile) {
        if (!Files.isRegularFile(stateFile)) {
            return null;
        }
        try {
            JsonNode root = objectMapper.readTree(Files.readString(stateFile, StandardCharsets.UTF_8));
            return blankToNull(root.path("pascalProjectId").asText(null));
        } catch (Exception ex) {
            return null;
        }
    }

    private long readSceneModifiedAt(Path stateFile) {
        if (!Files.isRegularFile(stateFile)) {
            return 0L;
        }
        try {
            JsonNode root = objectMapper.readTree(Files.readString(stateFile, StandardCharsets.UTF_8));
            JsonNode value = root.path("sceneModifiedAt");
            return value.canConvertToLong() ? value.asLong(0L) : 0L;
        } catch (Exception ex) {
            return 0L;
        }
    }

    private JsonNode parseLastJsonLine(String output) {
        if (output == null || output.isBlank()) {
            return null;
        }
        String[] lines = output.split("\\R");
        for (int i = lines.length - 1; i >= 0; i--) {
            String line = lines[i].trim();
            if (!line.startsWith("{")) {
                continue;
            }
            try {
                return objectMapper.readTree(line);
            } catch (Exception ignored) {
                // try earlier line
            }
        }
        return null;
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

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static CompletableFuture<String> readAsync(InputStream stream) {
        return CompletableFuture.supplyAsync(() -> {
            try (InputStream input = stream) {
                return new String(input.readAllBytes(), StandardCharsets.UTF_8);
            } catch (IOException ex) {
                return "";
            }
        });
    }

    private static String tail(String text) {
        if (text == null || text.isBlank()) {
            return "未知错误";
        }
        String single = text.strip();
        return single.length() <= 600 ? single : single.substring(single.length() - 600);
    }
}
