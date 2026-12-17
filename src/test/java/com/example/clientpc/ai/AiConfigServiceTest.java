package com.example.clientpc.ai;

import com.example.clientpc.common.LocalApiException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AiConfigServiceTest {

    @TempDir
    Path tempDir;

    private ObjectMapper objectMapper;
    private Path configFile;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        configFile = tempDir.resolve("ai-config.json");
    }

    @Test
    void defaultsToDeepSeekAndReportsUnconfigured() {
        AiConfigService service = new AiConfigService(
                objectMapper, configFile.toString(), "", "", "", Map.of());

        AiConfigView view = service.view();

        assertThat(view.baseUrl()).isEqualTo(AiConfigService.DEFAULT_BASE_URL);
        assertThat(view.model()).isEqualTo(AiConfigService.DEFAULT_MODEL);
        assertThat(view.hasApiKey()).isFalse();
        assertThat(view.configured()).isFalse();
        assertThat(view.source()).isEqualTo("default");
    }

    @Test
    void readsApiKeyFromEnvironmentAndMasksIt() {
        AiConfigService service = new AiConfigService(
                objectMapper, configFile.toString(), "", "", "",
                Map.of("DEEPSEEK_API_KEY", "sk-test-1234567890"));

        AiConfigView view = service.view();

        assertThat(view.configured()).isTrue();
        assertThat(view.hasApiKey()).isTrue();
        assertThat(view.apiKeyHint()).isEqualTo("sk-t…7890");
        assertThat(view.source()).isEqualTo("env");
        assertThat(service.effective().apiKey()).isEqualTo("sk-test-1234567890");
    }

    @Test
    void savePersistsConfigAndKeepsExistingKeyWhenBlank() throws Exception {
        AiConfigService service = new AiConfigService(
                objectMapper, configFile.toString(), "", "", "", Map.of());

        AiConfigView saved = service.update(new AiConfigUpdateRequest(
                "https://api.deepseek.com/v1", "deepseek-chat", "sk-secret-abcdefgh", null));

        assertThat(saved.configured()).isTrue();
        assertThat(saved.hasApiKey()).isTrue();
        assertThat(saved.apiKeyHint()).isEqualTo("sk-s…efgh");
        assertThat(saved.source()).isEqualTo("file");
        assertThat(Files.readString(configFile)).contains("sk-secret-abcdefgh");

        AiConfigView updated = service.update(new AiConfigUpdateRequest(
                "https://dashscope.aliyuncs.com/compatible-mode/v1", "qwen-plus", null, null));
        assertThat(updated.model()).isEqualTo("qwen-plus");
        assertThat(updated.hasApiKey()).isTrue();
        assertThat(service.effective().apiKey()).isEqualTo("sk-secret-abcdefgh");

        AiConfigView cleared = service.update(new AiConfigUpdateRequest(
                "https://dashscope.aliyuncs.com/compatible-mode/v1", "qwen-plus", null, true));
        assertThat(cleared.hasApiKey()).isFalse();
        assertThat(cleared.configured()).isFalse();
    }

    @Test
    void allowsLocalEndpointWithoutApiKey() {
        AiConfigService service = new AiConfigService(
                objectMapper, configFile.toString(), "", "", "", Map.of());

        AiConfigView view = service.update(new AiConfigUpdateRequest(
                "http://127.0.0.1:11434/v1", "qwen2.5:7b", null, null));

        assertThat(view.configured()).isTrue();
        assertThat(view.hasApiKey()).isFalse();
    }

    @Test
    void rejectsInvalidBaseUrlAndBlankModel() {
        AiConfigService service = new AiConfigService(
                objectMapper, configFile.toString(), "", "", "", Map.of());

        assertThatThrownBy(() -> service.update(new AiConfigUpdateRequest(
                "ftp://example.com", "model", null, null)))
                .isInstanceOf(LocalApiException.class)
                .hasMessageContaining("http");
        assertThatThrownBy(() -> service.update(new AiConfigUpdateRequest(
                "http://localhost:11434/v1", " ", null, null)))
                .isInstanceOf(LocalApiException.class)
                .hasMessageContaining("模型");
    }
}
