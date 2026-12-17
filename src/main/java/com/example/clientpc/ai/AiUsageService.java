package com.example.clientpc.ai;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.Map;

@Service
public class AiUsageService {

    private static final Logger log = LoggerFactory.getLogger(AiUsageService.class);

    private final ObjectMapper objectMapper;
    private final Path usageFile;

    public AiUsageService(
            ObjectMapper objectMapper,
            @Value("${app.ai.usage-file:./data/ai-usage.jsonl}") String usageFile
    ) {
        this.objectMapper = objectMapper;
        this.usageFile = Paths.get(usageFile).toAbsolutePath().normalize();
    }

    public synchronized void record(
            String projectId,
            AiUsage usage,
            boolean success,
            int toolCalls,
            boolean sceneChanged
    ) {
        if (usage == null) {
            return;
        }
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("ts", System.currentTimeMillis());
        line.put("projectId", projectId);
        line.put("model", usage.model() == null ? "" : usage.model());
        line.put("promptTokens", usage.promptTokens());
        line.put("completionTokens", usage.completionTokens());
        line.put("totalTokens", usage.totalTokens());
        line.put("calls", usage.calls());
        line.put("latencyMs", usage.latencyMs());
        line.put("toolCalls", toolCalls);
        line.put("success", success);
        line.put("sceneChanged", sceneChanged);
        try {
            Path parent = usageFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(
                    usageFile,
                    objectMapper.writeValueAsString(line) + System.lineSeparator(),
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND
            );
        } catch (IOException | RuntimeException ex) {
            log.warn("[AI] usage-record-failed path={} error={}", usageFile, ex.getMessage());
        }
    }

    public synchronized AiUsageSummary summary(String projectId) {
        if (!Files.isRegularFile(usageFile)) {
            return AiUsageSummary.zero();
        }
        long calls = 0;
        long promptTokens = 0;
        long completionTokens = 0;
        long totalTokens = 0;
        try {
            for (String line : Files.readAllLines(usageFile, StandardCharsets.UTF_8)) {
                if (line == null || line.isBlank()) {
                    continue;
                }
                JsonNode node;
                try {
                    node = objectMapper.readTree(line);
                } catch (Exception ignored) {
                    continue;
                }
                if (node == null || !projectId.equals(node.path("projectId").asText(""))) {
                    continue;
                }
                calls += node.path("calls").asLong(0);
                promptTokens += node.path("promptTokens").asLong(0);
                completionTokens += node.path("completionTokens").asLong(0);
                totalTokens += node.path("totalTokens").asLong(0);
            }
        } catch (IOException ex) {
            log.warn("[AI] usage-summary-failed path={} error={}", usageFile, ex.getMessage());
        }
        return new AiUsageSummary(calls, promptTokens, completionTokens, totalTokens);
    }
}
