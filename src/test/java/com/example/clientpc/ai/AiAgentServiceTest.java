package com.example.clientpc.ai;

import com.example.clientpc.common.LocalApiException;
import com.example.clientpc.pascal.PascalOpenResult;
import com.example.clientpc.pascal.PascalUseCase;
import com.example.clientpc.project.Project;
import com.example.clientpc.project.ProjectRepository;
import com.example.clientpc.project.ProjectStorage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AiAgentServiceTest {

    @TempDir
    Path tempDir;

    private ObjectMapper objectMapper;
    private ProjectRepository projects;
    private ProjectStorage storage;
    private PascalUseCase pascal;
    private AiConfigService configService;
    private AiUsageService usageService;
    private Path projectDir;
    private AiAgentService service;
    private final Deque<String> sidecarResponses = new ArrayDeque<>();
    private final List<String> sidecarRequests = new ArrayList<>();

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        projects = mock(ProjectRepository.class);
        when(projects.findById("p1")).thenReturn(Optional.of(project("p1", "我的家")));
        when(projects.findById("missing")).thenReturn(Optional.empty());
        storage = new ProjectStorage(tempDir.resolve("projects").toString());
        pascal = mock(PascalUseCase.class);
        configService = new AiConfigService(
                objectMapper,
                tempDir.resolve("ai-config.json").toString(),
                "", "", "", Map.of());
        configService.update(new AiConfigUpdateRequest(
                "http://127.0.0.1:11434/v1", "mock-model", null, null));
        usageService = new AiUsageService(objectMapper, tempDir.resolve("ai-usage.jsonl").toString());
        projectDir = storage.projectDirectory("p1");
        service = new AiAgentService(
                projects,
                storage,
                pascal,
                configService,
                requests -> {
                    sidecarRequests.add(requests);
                    return sidecarResponses.isEmpty() ? "{}" : sidecarResponses.removeFirst();
                },
                usageService,
                objectMapper,
                tempDir.resolve("pascal").toString()
        );
        writePascalState("fps-p1-abc");
    }

    @Test
    void chatRunsSidecarRecordsHistoryAndMarksRenderStale() throws Exception {
        sidecarResponses.add("""
                {
                  "success": true,
                  "status": "done",
                  "reply": "已在客厅放置沙发。",
                  "trace": [
                    {"name":"search_assets","arguments":"{}","ok":true,"summary":"找到 sofa","durationMs":12},
                    {"name":"verify_scene","arguments":"{}","ok":true,"summary":"通过","durationMs":30}
                  ],
                  "usage": {"promptTokens":120,"completionTokens":30,"totalTokens":150,"calls":2,"latencyMs":500,"model":"mock-model"},
                  "sceneChanged": true,
                  "iterations": 2
                }
                """);

        AiChatResult result = service.chat("p1", "在客厅放一个三人沙发");

        assertThat(result.status()).isEqualTo("done");
        assertThat(result.reply()).isEqualTo("已在客厅放置沙发。");
        assertThat(result.sceneChanged()).isTrue();
        assertThat(result.toolCalls()).hasSize(2);
        assertThat(result.messages()).hasSize(2);
        assertThat(result.messages().get(0).role()).isEqualTo("user");
        assertThat(result.messages().get(1).role()).isEqualTo("assistant");
        assertThat(result.usageSummary().calls()).isEqualTo(2);
        assertThat(result.usageSummary().totalTokens()).isEqualTo(150);

        JsonNode request = objectMapper.readTree(sidecarRequests.get(0));
        assertThat(request.path("pascalProjectId").asText()).isEqualTo("fps-p1-abc");
        assertThat(request.path("projectName").asText()).isEqualTo("我的家");
        assertThat(request.path("llm").path("model").asText()).isEqualTo("mock-model");
        assertThat(request.path("llm").path("apiKey").asText()).isEmpty();
        assertThat(request.path("userMessage").asText()).isEqualTo("在客厅放一个三人沙发");
        assertThat(Files.exists(projectDir.resolve("ai-chat.json"))).isTrue();
        assertThat(Files.readString(projectDir.resolve("pascal.project.json"))).contains("sceneModifiedAt");
        verify(pascal, never()).open(anyString());

        AiChatState state = service.state("p1");
        assertThat(state.messages()).hasSize(2);
        assertThat(state.pending()).isNull();
        assertThat(state.usage().totalTokens()).isEqualTo(150);
    }

    @Test
    void chatInitializesPascalSceneWhenMappingMissing() throws Exception {
        Files.deleteIfExists(projectDir.resolve("pascal.project.json"));
        when(pascal.open("p1")).thenAnswer(invocation -> {
            Files.writeString(projectDir.resolve("pascal.project.json"), """
                    {"pascalProjectId":"fps-p1-new","annotationHash":"new"}
                    """);
            return new PascalOpenResult(
                    "http://pascal.localhost:1/project/fps-p1-new",
                    "p1", "fps-p1-new", "pascal.scene.json",
                    10, 4, 1, 1, 1
            );
        });
        sidecarResponses.add("""
                {"success":true,"status":"done","reply":"未修改场景。","trace":[],"usage":{"calls":1,"totalTokens":5,"model":"mock-model"},"sceneChanged":false}
                """);

        AiChatResult result = service.chat("p1", "介绍一下当前户型");

        assertThat(result.status()).isEqualTo("done");
        verify(pascal).open("p1");
        JsonNode request = objectMapper.readTree(sidecarRequests.get(0));
        assertThat(request.path("pascalProjectId").asText()).isEqualTo("fps-p1-new");
        assertThat(Files.readString(projectDir.resolve("pascal.project.json"))).doesNotContain("sceneModifiedAt");
    }

    @Test
    void destructiveToolPausesAndConfirmResumesWithApproval() throws Exception {
        sidecarResponses.add("""
                {
                  "success": true,
                  "status": "confirm_required",
                  "pending": {
                    "message": "大模型请求执行破坏性操作，需要你确认后才会执行：删除节点 item_1 及其附属内容",
                    "calls": [{"name":"delete_node","arguments":"{\\"id\\":\\"item_1\\"}","description":"删除节点 item_1 及其附属内容"}]
                  },
                  "state": {"conversation":[{"role":"user","content":"删除床头柜"}],"remainingToolCalls":[{"id":"call_1"}],"userPrompt":"删除床头柜"},
                  "trace": [{"name":"design_brief","arguments":"{}","ok":true,"summary":"准备设计简报","durationMs":5}],
                  "usage": {"promptTokens":100,"completionTokens":20,"totalTokens":120,"calls":1,"latencyMs":100,"model":"mock-model"},
                  "sceneChanged": false,
                  "iterations": 1
                }
                """);

        AiChatResult first = service.chat("p1", "删除床头柜");

        assertThat(first.status()).isEqualTo("confirm_required");
        assertThat(first.pending()).isNotNull();
        assertThat(first.pending().calls()).hasSize(1);
        assertThat(first.pending().calls().get(0).name()).isEqualTo("delete_node");
        assertThat(first.messages()).hasSize(1);
        assertThat(Files.exists(projectDir.resolve("ai-pending.json"))).isTrue();
        assertThat(Files.readString(projectDir.resolve("pascal.project.json"))).doesNotContain("sceneModifiedAt");

        assertThatThrownBy(() -> service.chat("p1", "另一个需求"))
                .isInstanceOf(LocalApiException.class)
                .satisfies(ex -> assertThat(((LocalApiException) ex).getStatus()).isEqualTo(HttpStatus.CONFLICT));

        sidecarResponses.add("""
                {
                  "success": true,
                  "status": "done",
                  "reply": "已删除床头柜。",
                  "trace": [
                    {"name":"delete_node","arguments":"{\\"id\\":\\"item_1\\"}","ok":true,"summary":"已删除","durationMs":8},
                    {"name":"verify_scene","arguments":"{}","ok":true,"summary":"通过","durationMs":9}
                  ],
                  "usage": {"promptTokens":180,"completionTokens":30,"totalTokens":210,"calls":2,"latencyMs":300,"model":"mock-model"},
                  "sceneChanged": true,
                  "iterations": 2
                }
                """);

        AiChatResult second = service.confirm("p1", true);

        assertThat(second.status()).isEqualTo("done");
        assertThat(second.reply()).isEqualTo("已删除床头柜。");
        assertThat(second.pending()).isNull();
        assertThat(second.messages()).hasSize(2);
        assertThat(second.messages().get(1).role()).isEqualTo("assistant");
        assertThat(Files.exists(projectDir.resolve("ai-pending.json"))).isFalse();
        assertThat(Files.readString(projectDir.resolve("pascal.project.json"))).contains("sceneModifiedAt");
        assertThat(second.usageSummary().totalTokens()).isEqualTo(210);

        JsonNode resume = objectMapper.readTree(sidecarRequests.get(1)).path("resume");
        assertThat(resume.path("approve").asBoolean()).isTrue();
        assertThat(resume.path("state").path("userPrompt").asText()).isEqualTo("删除床头柜");
        assertThat(sidecarRequests.get(1)).doesNotContain("userMessage");
    }

    @Test
    void chatReportsMissingConfigWithoutCallingSidecar() {
        configService = new AiConfigService(
                objectMapper,
                tempDir.resolve("missing-config.json").toString(),
                "", "", "", Map.of());
        AiAgentService unconfigured = new AiAgentService(
                projects, storage, pascal, configService,
                requests -> {
                    sidecarRequests.add(requests);
                    return "{}";
                },
                usageService, objectMapper, tempDir.resolve("pascal").toString());

        assertThatThrownBy(() -> unconfigured.chat("p1", "换个地板"))
                .isInstanceOf(LocalApiException.class)
                .hasMessageContaining("尚未配置大模型");
        assertThat(sidecarRequests).isEmpty();
    }

    @Test
    void mapsSidecarLlmFailureToBadGateway() {
        sidecarResponses.add("""
                {"success":false,"stage":"llm","message":"大模型接口返回 HTTP 401（请检查 API Key）"}
                """);

        assertThatThrownBy(() -> service.chat("p1", "换个地板"))
                .isInstanceOf(LocalApiException.class)
                .hasMessageContaining("401")
                .satisfies(ex -> assertThat(((LocalApiException) ex).getStatus()).isEqualTo(HttpStatus.BAD_GATEWAY));
        assertThat(Files.exists(projectDir.resolve("ai-chat.json"))).isFalse();
    }

    @Test
    void clearRemovesHistoryAndPendingState() throws Exception {
        sidecarResponses.add("""
                {"success":true,"status":"done","reply":"好","trace":[],"usage":{"calls":1,"totalTokens":1,"model":"mock-model"},"sceneChanged":false}
                """);
        service.chat("p1", "你好");
        Files.writeString(projectDir.resolve("ai-pending.json"), "{}");

        AiChatState cleared = service.clear("p1");

        assertThat(cleared.messages()).isEmpty();
        assertThat(cleared.pending()).isNull();
        assertThat(Files.exists(projectDir.resolve("ai-chat.json"))).isFalse();
        assertThat(Files.exists(projectDir.resolve("ai-pending.json"))).isFalse();
    }

    private void writePascalState(String pascalProjectId) {
        try {
            Files.createDirectories(projectDir);
            Files.writeString(projectDir.resolve("pascal.project.json"), """
                    {"pascalProjectId":"%s","annotationHash":"abc"}
                    """.formatted(pascalProjectId));
        } catch (Exception ex) {
            throw new RuntimeException(ex);
        }
    }

    private Project project(String id, String name) {
        return new Project(
                id, name, 100L, 200L, "original.png", "plan.png", "image/png",
                800, 600, "thumbnail.png",
                null, null, null, null, null, null, null,
                "{\"nodes\":[],\"walls\":[],\"openings\":[]}",
                3
        );
    }
}
