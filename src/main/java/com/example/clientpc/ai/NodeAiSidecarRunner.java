package com.example.clientpc.ai;

import com.example.clientpc.common.LocalApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

@Service
public class NodeAiSidecarRunner implements AiSidecarRunner {

    private static final Logger log = LoggerFactory.getLogger(NodeAiSidecarRunner.class);

    private final ObjectMapper objectMapper;
    private final String nodePath;
    private final Path sidecarDir;
    private final long timeoutSeconds;

    public NodeAiSidecarRunner(
            ObjectMapper objectMapper,
            @Value("${app.pascal.node-path:node}") String nodePath,
            @Value("${app.pascal.sidecar-dir:./pascal-sidecar}") String sidecarDir,
            @Value("${app.ai.timeout-seconds:300}") long timeoutSeconds
    ) {
        this.objectMapper = objectMapper;
        this.nodePath = nodePath;
        this.sidecarDir = Paths.get(sidecarDir).toAbsolutePath().normalize();
        this.timeoutSeconds = Math.max(60, timeoutSeconds);
    }

    @Override
    public String run(String requestJson) {
        List<String> command = new ArrayList<>();
        command.add(nodePath);
        command.add(sidecarDir.resolve("src").resolve("ai-edit.mjs").toString());
        command.add("--stdin");

        ProcessBuilder builder = new ProcessBuilder(command);
        builder.directory(sidecarDir.toFile());
        builder.environment().put("PASCAL_SIDECAR", "1");

        Process process;
        try {
            process = builder.start();
        } catch (IOException ex) {
            throw new LocalApiException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "无法启动 AI 修改进程，请确认 Node 与 pascal-sidecar 已安装"
            );
        }

        CompletableFuture<Void> writer = CompletableFuture.runAsync(() -> {
            try (OutputStream out = process.getOutputStream()) {
                out.write(requestJson.getBytes(StandardCharsets.UTF_8));
            } catch (IOException ignored) {
                // 进程提前退出时由输出与退出码判断错误
            }
        });
        CompletableFuture<String> stdout = readAsync(process.getInputStream());
        CompletableFuture<String> stderr = readAsync(process.getErrorStream());

        boolean finished;
        try {
            finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
            throw new LocalApiException(HttpStatus.INTERNAL_SERVER_ERROR, "AI 修改被中断");
        }
        if (!finished) {
            process.destroyForcibly();
            throw new LocalApiException(HttpStatus.GATEWAY_TIMEOUT, "AI 修改超时，请稍后重试");
        }

        writer.join();
        String output = stdout.join().trim();
        String errorOutput = stderr.join().trim();
        JsonNode structured = parseLastJsonLine(output);
        if (structured == null) {
            log.error("[AI] sidecar-no-json exit={} stderr={}", process.exitValue(), tail(errorOutput));
            throw new LocalApiException(
                    HttpStatus.BAD_GATEWAY,
                    "AI 修改失败：" + (errorOutput.isBlank() ? "未返回有效结果" : tail(errorOutput))
            );
        }
        if (process.exitValue() != 0) {
            log.warn("[AI] sidecar-exit={} stderr={}", process.exitValue(), tail(errorOutput));
        }
        return output;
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
                // 尝试更早一行
            }
        }
        return null;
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
        return singleLine.length() <= 600 ? singleLine : singleLine.substring(singleLine.length() - 600);
    }
}
