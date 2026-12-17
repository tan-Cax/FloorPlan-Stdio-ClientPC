package com.example.clientpc.ai;

import com.example.clientpc.common.LocalApiException;
import com.example.clientpc.pascal.PascalOpenResult;
import com.example.clientpc.pascal.PascalUseCase;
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
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class AiAgentService {

    private static final Logger log = LoggerFactory.getLogger(AiAgentService.class);
    private static final int MAX_HISTORY_MESSAGES = 80;
    private static final int MAX_CONTEXT_MESSAGES = 20;
    private static final int MAX_ITERATIONS = 12;

    private final ProjectRepository projects;
    private final ProjectStorage storage;
    private final PascalUseCase pascal;
    private final AiConfigService configService;
    private final AiSidecarRunner runner;
    private final AiUsageService usageService;
    private final ObjectMapper objectMapper;
    private final Path pascalHome;

    public AiAgentService(
            ProjectRepository projects,
            ProjectStorage storage,
            PascalUseCase pascal,
            AiConfigService configService,
            AiSidecarRunner runner,
            AiUsageService usageService,
            ObjectMapper objectMapper,
            @Value("${app.pascal.home:./data/pascal}") String pascalHome
    ) {
        this.projects = projects;
        this.storage = storage;
        this.pascal = pascal;
        this.configService = configService;
        this.runner = runner;
        this.usageService = usageService;
        this.objectMapper = objectMapper;
        this.pascalHome = Paths.get(pascalHome).toAbsolutePath().normalize();
    }

    public AiChatState state(String projectId) {
        Project project = requireProject(projectId);
        Path projectDir = storage.projectDirectory(project.id());
        List<AiChatMessage> messages = readHistory(projectDir);
        AiPendingState pending = readPending(projectDir);
        return new AiChatState(
                messages,
                pending == null ? null : pending.view(),
                usageService.summary(projectId)
        );
    }

    public AiChatResult chat(String projectId, String rawMessage) {
        String message = rawMessage == null ? "" : rawMessage.trim();
        if (message.isBlank()) {
            throw LocalApiException.badRequest("请输入修改需求");
        }
        if (message.length() > 2000) {
            throw LocalApiException.badRequest("需求内容不能超过 2000 字");
        }

        Project project = requireProject(projectId);
        Path projectDir = storage.projectDirectory(project.id());
        if (readPending(projectDir) != null) {
            throw new LocalApiException(HttpStatus.CONFLICT, "有等待确认的破坏性操作，请先确认或取消");
        }
        AiConfig config = requireConfigured();
        String pascalProjectId = ensurePascalProject(project.id(), projectDir);

        List<AiChatMessage> history = new ArrayList<>(readHistory(projectDir));
        Map<String, Object> request = buildBaseRequest(project, pascalProjectId, config);
        request.put("messages", buildLlmHistory(history));
        request.put("userMessage", message);

        JsonNode result = runSidecar(request);
        String status = result.path("status").asText("done");
        List<AiToolTrace> trace = parseTrace(result.path("trace"));
        AiUsage usage = parseUsage(result.path("usage"), config.model());
        boolean sceneChanged = result.path("sceneChanged").asBoolean(false);
        long now = System.currentTimeMillis();

        if ("confirm_required".equals(status)) {
            AiPendingState pending = buildPending(result, message, config, now);
            history.add(AiChatMessage.user(message, now));
            history = trimHistory(history);
            writeHistory(projectDir, history);
            writePending(projectDir, pending);
            log.info("[AI] chat-confirm-required projectId={} calls={} prompt={}",
                    projectId, pending.view().calls().size(), preview(message));
            return new AiChatResult(
                    "confirm_required",
                    null,
                    trace,
                    usage,
                    sceneChanged,
                    pending.view(),
                    history,
                    usageService.summary(projectId)
            );
        }

        String reply = result.path("reply").asText("").trim();
        if (reply.isEmpty()) {
            reply = sceneChanged ? "已完成场景修改。" : "大模型未返回文字说明。";
        }
        history.add(AiChatMessage.user(message, now));
        history.add(AiChatMessage.assistant(reply, now, trace, usage));
        history = trimHistory(history);
        writeHistory(projectDir, history);
        deletePending(projectDir);
        if (sceneChanged) {
            markSceneModified(projectDir);
        }
        usageService.record(projectId, usage, true, trace.size(), sceneChanged);
        log.info("[AI] chat-done projectId={} sceneChanged={} tools={} tokens={} model={}",
                projectId, sceneChanged, trace.size(), usage.totalTokens(), usage.model());
        return new AiChatResult(
                "done",
                reply,
                trace,
                usage,
                sceneChanged,
                null,
                history,
                usageService.summary(projectId)
        );
    }

    public AiChatResult confirm(String projectId, boolean approve) {
        Project project = requireProject(projectId);
        Path projectDir = storage.projectDirectory(project.id());
        AiPendingState pending = readPending(projectDir);
        if (pending == null) {
            throw LocalApiException.badRequest("没有待确认的操作");
        }
        AiConfig config = requireConfigured();
        String pascalProjectId = ensurePascalProject(project.id(), projectDir);

        Map<String, Object> request = buildBaseRequest(project, pascalProjectId, config);
        Map<String, Object> resume = new LinkedHashMap<>();
        try {
            resume.put("state", objectMapper.readTree(pending.sidecarStateJson()));
        } catch (Exception ex) {
            deletePending(projectDir);
            throw new LocalApiException(HttpStatus.INTERNAL_SERVER_ERROR, "待确认状态已损坏，请重新发起需求");
        }
        resume.put("approve", approve);
        request.put("resume", resume);

        JsonNode result = runSidecar(request);
        String status = result.path("status").asText("done");
        List<AiToolTrace> trace = parseTrace(result.path("trace"));
        AiUsage usage = parseUsage(result.path("usage"), config.model());
        boolean sceneChanged = result.path("sceneChanged").asBoolean(false);
        long now = System.currentTimeMillis();

        if ("confirm_required".equals(status)) {
            // 继续执行过程中又遇到下一批破坏性操作，更新待确认内容。
            AiPendingState nextPending = buildPending(result, pending.prompt(), config, now);
            writePending(projectDir, nextPending);
            return new AiChatResult(
                    "confirm_required",
                    null,
                    trace,
                    usage,
                    sceneChanged,
                    nextPending.view(),
                    readHistory(projectDir),
                    usageService.summary(projectId)
            );
        }

        String reply = result.path("reply").asText("").trim();
        if (reply.isEmpty()) {
            reply = sceneChanged ? "已完成场景修改。" : "大模型未返回文字说明。";
        }
        List<AiChatMessage> history = new ArrayList<>(readHistory(projectDir));
        history.add(AiChatMessage.assistant(reply, now, trace, usage));
        history = trimHistory(history);
        writeHistory(projectDir, history);
        deletePending(projectDir);
        if (sceneChanged) {
            markSceneModified(projectDir);
        }
        usageService.record(projectId, usage, true, trace.size(), sceneChanged);
        log.info("[AI] confirm-done projectId={} approve={} sceneChanged={} tools={} tokens={}",
                projectId, approve, sceneChanged, trace.size(), usage.totalTokens());
        return new AiChatResult(
                "done",
                reply,
                trace,
                usage,
                sceneChanged,
                null,
                history,
                usageService.summary(projectId)
        );
    }

    public AiChatState clear(String projectId) {
        Project project = requireProject(projectId);
        Path projectDir = storage.projectDirectory(project.id());
        deletePending(projectDir);
        try {
            Files.deleteIfExists(chatFile(projectDir));
        } catch (IOException ex) {
            throw new LocalApiException(HttpStatus.INTERNAL_SERVER_ERROR, "清空 AI 对话失败：" + ex.getMessage());
        }
        return state(projectId);
    }

    private Project requireProject(String projectId) {
        if (projectId == null || projectId.isBlank()) {
            throw LocalApiException.notFound("项目不存在");
        }
        return projects.findById(projectId)
                .orElseThrow(() -> LocalApiException.notFound("项目不存在"));
    }

    private AiConfig requireConfigured() {
        AiConfig config = configService.effective();
        if (!configService.isConfigured(config)) {
            throw LocalApiException.badRequest("尚未配置大模型 API，请先在 AI 助手中填写 API 地址、模型和 API Key");
        }
        return config;
    }

    private String ensurePascalProject(String projectId, Path projectDir) {
        Path stateFile = projectDir.resolve("pascal.project.json");
        if (Files.isRegularFile(stateFile)) {
            try {
                JsonNode root = objectMapper.readTree(Files.readString(stateFile, StandardCharsets.UTF_8));
                String existing = root.path("pascalProjectId").asText("").trim();
                if (!existing.isBlank()) {
                    return existing;
                }
            } catch (Exception ex) {
                log.warn("[AI] pascal-project-read-failed projectId={} error={}", projectId, ex.getMessage());
            }
        }
        PascalOpenResult opened = pascal.open(projectId);
        String pascalProjectId = opened == null ? "" : opened.pascalProjectId();
        if (pascalProjectId == null || pascalProjectId.isBlank()) {
            throw new LocalApiException(HttpStatus.INTERNAL_SERVER_ERROR, "无法初始化 Pascal 场景，请先点击“Pascal 灰模”");
        }
        return pascalProjectId;
    }

    private Map<String, Object> buildBaseRequest(Project project, String pascalProjectId, AiConfig config) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("pascalHome", pascalHome.toString());
        root.put("dataDir", pascalHome.resolve("data").toString());
        root.put("pascalProjectId", pascalProjectId);
        root.put("projectName", project.name());
        Map<String, Object> llm = new LinkedHashMap<>();
        llm.put("baseUrl", config.baseUrl());
        llm.put("apiKey", config.apiKey());
        llm.put("model", config.model());
        llm.put("timeoutMs", 90_000);
        root.put("llm", llm);
        root.put("maxIterations", MAX_ITERATIONS);
        return root;
    }

    private List<Map<String, String>> buildLlmHistory(List<AiChatMessage> history) {
        List<Map<String, String>> result = new ArrayList<>();
        int start = Math.max(0, history.size() - MAX_CONTEXT_MESSAGES);
        for (int i = start; i < history.size(); i++) {
            AiChatMessage message = history.get(i);
            if (message == null || message.content() == null || message.content().isBlank()) {
                continue;
            }
            if (!"user".equals(message.role()) && !"assistant".equals(message.role())) {
                continue;
            }
            Map<String, String> entry = new LinkedHashMap<>();
            entry.put("role", message.role());
            entry.put("content", message.content());
            result.add(entry);
        }
        return result;
    }

    private JsonNode runSidecar(Map<String, Object> request) {
        String requestJson;
        try {
            requestJson = objectMapper.writeValueAsString(request);
        } catch (Exception ex) {
            throw new LocalApiException(HttpStatus.INTERNAL_SERVER_ERROR, "构造 AI 请求失败");
        }
        String stdout = runner.run(requestJson);
        JsonNode result = parseLastJsonLine(stdout);
        if (result == null || !result.isObject()) {
            throw new LocalApiException(HttpStatus.BAD_GATEWAY, "AI 修改失败：未返回有效结果");
        }
        if (!result.path("success").asBoolean(false)) {
            String stage = result.path("stage").asText("");
            String message = result.path("message").asText("AI 修改失败");
            HttpStatus status = switch (stage) {
                case "input", "config" -> HttpStatus.BAD_REQUEST;
                case "mcp" -> HttpStatus.SERVICE_UNAVAILABLE;
                default -> HttpStatus.BAD_GATEWAY;
            };
            throw new LocalApiException(status, message);
        }
        return result;
    }

    private JsonNode parseLastJsonLine(String output) {
        if (output == null || output.isBlank()) {
            return null;
        }
        String trimmed = output.trim();
        try {
            JsonNode whole = objectMapper.readTree(trimmed);
            if (whole != null && whole.isObject()) {
                return whole;
            }
        } catch (Exception ignored) {
            // 不是完整的单个 JSON，尝试从末尾逐行查找
        }
        String[] lines = trimmed.split("\\R");
        for (int i = lines.length - 1; i >= 0; i--) {
            String line = lines[i].trim();
            if (!line.startsWith("{")) {
                continue;
            }
            try {
                JsonNode node = objectMapper.readTree(line);
                if (node != null && node.isObject()) {
                    return node;
                }
            } catch (Exception ignored) {
                // 尝试更早一行
            }
        }
        return null;
    }

    private AiPendingState buildPending(JsonNode result, String prompt, AiConfig config, long now) {
        JsonNode pendingNode = result.path("pending");
        List<AiPendingCall> calls = new ArrayList<>();
        JsonNode callsNode = pendingNode.path("calls");
        if (callsNode.isArray()) {
            for (JsonNode call : callsNode) {
                calls.add(new AiPendingCall(
                        call.path("name").asText(""),
                        call.path("arguments").asText(""),
                        call.path("description").asText("")
                ));
            }
        }
        String id = UUID.randomUUID().toString();
        String message = pendingNode.path("message").asText("大模型请求执行破坏性操作，需要你确认");
        AiPendingView view = new AiPendingView(id, message, calls, now);
        JsonNode stateNode = result.path("state");
        if (stateNode.isMissingNode() || stateNode.isNull()) {
            throw new LocalApiException(HttpStatus.BAD_GATEWAY, "AI 修改失败：缺少待确认状态");
        }
        String stateJson;
        try {
            stateJson = objectMapper.writeValueAsString(stateNode);
        } catch (Exception ex) {
            throw new LocalApiException(HttpStatus.INTERNAL_SERVER_ERROR, "保存待确认状态失败");
        }
        return new AiPendingState(
                id,
                prompt,
                view,
                stateJson,
                parseTrace(result.path("trace")),
                parseUsage(result.path("usage"), config.model()),
                result.path("sceneChanged").asBoolean(false),
                now
        );
    }

    private List<AiToolTrace> parseTrace(JsonNode node) {
        List<AiToolTrace> trace = new ArrayList<>();
        if (node == null || !node.isArray()) {
            return trace;
        }
        for (JsonNode item : node) {
            trace.add(new AiToolTrace(
                    item.path("name").asText(""),
                    item.path("arguments").asText(""),
                    item.path("ok").asBoolean(false),
                    item.path("summary").asText(""),
                    item.path("durationMs").asLong(0)
            ));
        }
        return trace;
    }

    private AiUsage parseUsage(JsonNode node, String defaultModel) {
        if (node == null || !node.isObject()) {
            return AiUsage.zero(defaultModel);
        }
        return new AiUsage(
                node.path("promptTokens").asLong(0),
                node.path("completionTokens").asLong(0),
                node.path("totalTokens").asLong(0),
                node.path("calls").asInt(0),
                node.path("latencyMs").asLong(0),
                node.path("model").asText(defaultModel == null ? "" : defaultModel)
        );
    }

    private void markSceneModified(Path projectDir) {
        Path stateFile = projectDir.resolve("pascal.project.json");
        if (!Files.isRegularFile(stateFile)) {
            return;
        }
        try {
            JsonNode root = objectMapper.readTree(Files.readString(stateFile, StandardCharsets.UTF_8));
            if (root instanceof ObjectNode objectNode) {
                objectNode.put("sceneModifiedAt", System.currentTimeMillis());
                writeJsonAtomic(stateFile, objectNode);
            }
        } catch (Exception ex) {
            log.warn("[AI] mark-scene-modified-failed dir={} error={}", projectDir, ex.getMessage());
        }
    }

    private Path chatFile(Path projectDir) {
        return projectDir.resolve("ai-chat.json");
    }

    private Path pendingFile(Path projectDir) {
        return projectDir.resolve("ai-pending.json");
    }

    private List<AiChatMessage> readHistory(Path projectDir) {
        Path file = chatFile(projectDir);
        if (!Files.isRegularFile(file)) {
            return new ArrayList<>();
        }
        try {
            JsonNode root = objectMapper.readTree(Files.readString(file, StandardCharsets.UTF_8));
            JsonNode messagesNode = root.path("messages");
            List<AiChatMessage> messages = new ArrayList<>();
            if (messagesNode.isArray()) {
                for (JsonNode item : messagesNode) {
                    String role = item.path("role").asText("");
                    if (!"user".equals(role) && !"assistant".equals(role)) {
                        continue;
                    }
                    JsonNode usageNode = item.path("usage");
                    AiUsage usage = usageNode.isObject()
                            ? parseUsage(usageNode, usageNode.path("model").asText(""))
                            : null;
                    messages.add(new AiChatMessage(
                            role,
                            item.path("content").asText(""),
                            item.path("createdAt").asLong(0),
                            parseTrace(item.path("toolCalls")),
                            usage
                    ));
                }
            }
            return messages;
        } catch (Exception ex) {
            log.warn("[AI] chat-history-read-failed path={} error={}", file, ex.getMessage());
            return new ArrayList<>();
        }
    }

    private void writeHistory(Path projectDir, List<AiChatMessage> history) {
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("messages", history);
        doc.put("updatedAt", System.currentTimeMillis());
        try {
            writeJsonAtomic(chatFile(projectDir), doc);
        } catch (Exception ex) {
            throw new LocalApiException(HttpStatus.INTERNAL_SERVER_ERROR, "保存 AI 对话记录失败");
        }
    }

    private List<AiChatMessage> trimHistory(List<AiChatMessage> history) {
        if (history.size() <= MAX_HISTORY_MESSAGES) {
            return history;
        }
        return new ArrayList<>(history.subList(history.size() - MAX_HISTORY_MESSAGES, history.size()));
    }

    private AiPendingState readPending(Path projectDir) {
        Path file = pendingFile(projectDir);
        if (!Files.isRegularFile(file)) {
            return null;
        }
        try {
            return objectMapper.readValue(Files.readString(file, StandardCharsets.UTF_8), AiPendingState.class);
        } catch (Exception ex) {
            log.warn("[AI] pending-read-failed path={} error={}", file, ex.getMessage());
            return null;
        }
    }

    private void writePending(Path projectDir, AiPendingState pending) {
        try {
            writeJsonAtomic(pendingFile(projectDir), pending);
        } catch (Exception ex) {
            throw new LocalApiException(HttpStatus.INTERNAL_SERVER_ERROR, "保存待确认操作失败");
        }
    }

    private void deletePending(Path projectDir) {
        try {
            Files.deleteIfExists(pendingFile(projectDir));
        } catch (IOException ex) {
            log.warn("[AI] pending-delete-failed dir={} error={}", projectDir, ex.getMessage());
        }
    }

    private void writeJsonAtomic(Path target, Object payload) throws IOException {
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        String json = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(payload);
        Path temp = target.resolveSibling(target.getFileName().toString() + "." + System.nanoTime() + ".tmp");
        Files.writeString(temp, json, StandardCharsets.UTF_8);
        try {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException ex) {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static String preview(String text) {
        String single = text.replaceAll("\\s+", " ").trim();
        return single.length() <= 60 ? single : single.substring(0, 60) + "…";
    }
}
