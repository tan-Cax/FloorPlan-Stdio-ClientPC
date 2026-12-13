package com.example.clientpc.pascal;

import com.example.clientpc.ifc.IfcDocument;
import com.example.clientpc.ifc.IfcExportUseCase;
import com.example.clientpc.pascal.PascalOpenResult;
import com.example.clientpc.pascal.PascalUseCase;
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
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

@Service
public class PascalService implements PascalUseCase {

    private static final Logger log = LoggerFactory.getLogger(PascalService.class);

    private final ProjectRepository projects;
    private final ProjectStorage storage;
    private final IfcExportUseCase ifcExport;
    private final ObjectMapper objectMapper;
    private final String nodePath;
    private final Path sidecarDir;
    private final Path pascalHome;
    private final String runtimePath;
    private final long timeoutSeconds;

    public PascalService(
            ProjectRepository projects,
            ProjectStorage storage,
            IfcExportUseCase ifcExport,
            ObjectMapper objectMapper,
            @Value("${app.pascal.node-path:node}") String nodePath,
            @Value("${app.pascal.sidecar-dir:./pascal-sidecar}") String sidecarDir,
            @Value("${app.pascal.home:./data/pascal}") String pascalHome,
            @Value("${app.pascal.runtime-path:}") String runtimePath,
            @Value("${app.pascal.timeout-seconds:300}") long timeoutSeconds
    ) {
        this.projects = projects;
        this.storage = storage;
        this.ifcExport = ifcExport;
        this.objectMapper = objectMapper;
        this.nodePath = nodePath;
        this.sidecarDir = Paths.get(sidecarDir).toAbsolutePath().normalize();
        this.pascalHome = Paths.get(pascalHome).toAbsolutePath().normalize();
        this.runtimePath = runtimePath == null ? "" : runtimePath.trim();
        this.timeoutSeconds = Math.max(30, timeoutSeconds);
    }

    @Override
    public PascalOpenResult open(String projectId) {
        Project project = projects.findById(projectId)
                .orElseThrow(() -> LocalApiException.notFound("项目不存在"));

        String annotationJson = project.annotationJson();
        if (annotationJson == null || annotationJson.isBlank()) {
            throw LocalApiException.badRequest("标注数据为空，请先绘制墙体");
        }

        IfcDocument ifc = ifcExport.export(projectId);
        Path projectDir = storage.projectDirectory(projectId);
        Path ifcFile = projectDir.resolve("model.ifc");
        Path annotationFile = projectDir.resolve("pascal.annotation.json");
        Path sceneFile = projectDir.resolve("pascal.scene.json");

        try {
            Files.createDirectories(projectDir);
            Files.createDirectories(pascalHome);
            Files.write(ifcFile, ifc.content());
            Files.writeString(annotationFile, annotationJson, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new LocalApiException(HttpStatus.INTERNAL_SERVER_ERROR, "无法写入 Pascal 临时文件");
        }

        List<String> command = new ArrayList<>();
        command.add(nodePath);
        command.add(sidecarDir.resolve("src").resolve("prepare.mjs").toString());
        command.add("--ifc");
        command.add(ifcFile.toString());
        command.add("--annotation");
        command.add(annotationFile.toString());
        command.add("--out");
        command.add(sceneFile.toString());
        command.add("--project-id");
        command.add(projectId);
        command.add("--project-name");
        command.add(project.name());
        command.add("--pascal-home");
        command.add(pascalHome.toString());
        if (!runtimePath.isEmpty()) {
            command.add("--runtime");
            command.add(runtimePath);
        }

        ProcessBuilder builder = new ProcessBuilder(command);
        builder.directory(sidecarDir.toFile());
        builder.environment().put("PASCAL_SIDECAR", "1");

        Process process;
        try {
            process = builder.start();
        } catch (IOException ex) {
            throw new LocalApiException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "无法启动 Pascal，请确认 Node 已安装并执行过 pascal-sidecar/npm install"
            );
        }

        CompletableFuture<String> stdout = readAsync(process.getInputStream());
        CompletableFuture<String> stderr = readAsync(process.getErrorStream());

        boolean finished;
        try {
            finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
            throw new LocalApiException(HttpStatus.INTERNAL_SERVER_ERROR, "Pascal 启动被中断");
        }

        if (!finished) {
            process.destroyForcibly();
            throw new LocalApiException(HttpStatus.GATEWAY_TIMEOUT, "Pascal 启动超时");
        }

        String output = stdout.join().trim();
        String errorOutput = stderr.join().trim();

        JsonNode root = null;
        if (!output.isEmpty()) {
            try {
                root = objectMapper.readTree(output);
            } catch (Exception ex) {
                log.error("Pascal sidecar output is not valid JSON: {}", tail(output));
            }
        }

        if (root != null && root.has("success") && !root.path("success").asBoolean()) {
            String details = joinValidationErrors(root.path("validation").path("errors"));
            String message = root.path("message").asText("Pascal 场景校验未通过");
            throw new LocalApiException(
                    HttpStatus.BAD_REQUEST,
                    details.isEmpty() ? message : message + "：" + details
            );
        }

        if (process.exitValue() != 0) {
            log.error("Pascal sidecar failed: {}", tail(errorOutput));
            throw new LocalApiException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "Pascal 启动失败：" + tail(errorOutput)
            );
        }

        if (root == null || !root.path("success").asBoolean(false)) {
            log.error("Pascal sidecar returned no usable JSON: {}", tail(output));
            throw new LocalApiException(HttpStatus.INTERNAL_SERVER_ERROR, "Pascal 返回数据格式不正确");
        }

        log.info("[Pascal] open-success projectId={} editor={} rooms={}",
                projectId,
                root.path("editorUrl").asText(),
                root.path("validation").path("metrics").path("rooms").asInt(0));

        return new PascalOpenResult(
                root.path("editorUrl").asText(),
                projectId,
                root.path("pascalProjectId").asText(),
                root.path("sceneFile").asText(),
                root.path("nodeCount").asInt(0),
                root.path("wallCount").asInt(0),
                root.path("doorCount").asInt(0),
                root.path("windowCount").asInt(0),
                root.path("slabCount").asInt(0)
        );
    }

    private static String joinValidationErrors(JsonNode errors) {
        if (errors == null || !errors.isArray() || errors.size() == 0) {
            return "";
        }
        List<String> messages = new ArrayList<>();
        for (JsonNode error : errors) {
            messages.add(error.asText());
            if (messages.size() >= 3) {
                break;
            }
        }
        return String.join("；", messages);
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
        String singleLine = text.strip();
        return singleLine.length() <= 600
                ? singleLine
                : singleLine.substring(singleLine.length() - 600);
    }
}
