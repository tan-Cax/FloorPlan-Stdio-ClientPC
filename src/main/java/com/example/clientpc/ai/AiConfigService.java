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
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

@Service
public class AiConfigService {

    public static final String DEFAULT_BASE_URL = "https://api.deepseek.com/v1";
    public static final String DEFAULT_MODEL = "deepseek-chat";

    private static final Logger log = LoggerFactory.getLogger(AiConfigService.class);

    private final ObjectMapper objectMapper;
    private final Path configFile;
    private final String propertyBaseUrl;
    private final String propertyModel;
    private final String propertyApiKey;
    private final Map<String, String> environment;

    @org.springframework.beans.factory.annotation.Autowired
    public AiConfigService(
            ObjectMapper objectMapper,
            @Value("${app.ai.config-file:./data/ai-config.json}") String configFile,
            @Value("${app.ai.base-url:}") String baseUrl,
            @Value("${app.ai.model:}") String model,
            @Value("${app.ai.api-key:}") String apiKey
    ) {
        this(objectMapper, configFile, baseUrl, model, apiKey, System.getenv());
    }

    AiConfigService(
            ObjectMapper objectMapper,
            String configFile,
            String baseUrl,
            String model,
            String apiKey,
            Map<String, String> environment
    ) {
        this.objectMapper = objectMapper;
        this.configFile = Paths.get(configFile).toAbsolutePath().normalize();
        this.propertyBaseUrl = trimToEmpty(baseUrl);
        this.propertyModel = trimToEmpty(model);
        this.propertyApiKey = trimToEmpty(apiKey);
        this.environment = environment == null ? Map.of() : environment;
    }

    public AiConfigView view() {
        AiConfig effective = effective();
        boolean hasApiKey = !effective.apiKey().isBlank();
        String source = resolveSource();
        return new AiConfigView(
                effective.baseUrl(),
                effective.model(),
                hasApiKey,
                maskApiKey(effective.apiKey()),
                isConfigured(effective),
                source
        );
    }

    public AiConfig effective() {
        FileConfig file = readFile();
        String baseUrl = firstNonBlank(
                file.baseUrl(),
                propertyBaseUrl,
                environment.get("LLM_BASE_URL"),
                environment.get("DEEPSEEK_BASE_URL"),
                environment.get("OPENAI_BASE_URL"),
                DEFAULT_BASE_URL
        );
        String model = firstNonBlank(
                file.model(),
                propertyModel,
                environment.get("LLM_MODEL"),
                environment.get("DEEPSEEK_MODEL"),
                environment.get("OPENAI_MODEL"),
                DEFAULT_MODEL
        );
        String apiKey = firstNonBlank(
                file.apiKey(),
                propertyApiKey,
                environment.get("DEEPSEEK_API_KEY"),
                environment.get("OPENAI_API_KEY"),
                environment.get("DASHSCOPE_API_KEY"),
                environment.get("LLM_API_KEY"),
                ""
        );
        return new AiConfig(baseUrl, model, apiKey);
    }

    public boolean isConfigured(AiConfig config) {
        if (config == null || config.baseUrl().isBlank() || config.model().isBlank()) {
            return false;
        }
        return !config.apiKey().isBlank() || isLocalBaseUrl(config.baseUrl());
    }

    public AiConfigView update(AiConfigUpdateRequest request) {
        if (request == null) {
            throw LocalApiException.badRequest("请求参数不能为空");
        }
        String baseUrl = normalizeAndValidateBaseUrl(request.baseUrl());
        String model = trimToEmpty(request.model());
        if (model.isBlank()) {
            throw LocalApiException.badRequest("请填写模型名称");
        }
        if (model.length() > 120) {
            throw LocalApiException.badRequest("模型名称不能超过 120 个字符");
        }
        if (request.apiKey() != null && request.apiKey().trim().length() > 600) {
            throw LocalApiException.badRequest("API Key 不能超过 600 个字符");
        }

        FileConfig existing = readFile();
        String apiKey;
        if (Boolean.TRUE.equals(request.clearApiKey())) {
            apiKey = "";
        } else if (request.apiKey() != null && !request.apiKey().isBlank()) {
            apiKey = request.apiKey().trim();
        } else {
            apiKey = existing.apiKey();
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("baseUrl", baseUrl);
        payload.put("model", model);
        payload.put("apiKey", apiKey);
        payload.put("updatedAt", System.currentTimeMillis());
        writeAtomic(configFile, payload);
        log.info("[AI] config-saved baseUrl={} model={} hasApiKey={}", baseUrl, model, !apiKey.isBlank());
        return view();
    }

    private String normalizeAndValidateBaseUrl(String raw) {
        String baseUrl = trimToEmpty(raw);
        if (baseUrl.isBlank()) {
            throw LocalApiException.badRequest("请填写大模型 API 地址");
        }
        if (baseUrl.length() > 500) {
            throw LocalApiException.badRequest("API 地址不能超过 500 个字符");
        }
        try {
            URI uri = URI.create(baseUrl);
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            if (!scheme.equals("http") && !scheme.equals("https")) {
                throw LocalApiException.badRequest("API 地址必须以 http:// 或 https:// 开头");
            }
            if (uri.getHost() == null || uri.getHost().isBlank()) {
                throw LocalApiException.badRequest("API 地址缺少主机名");
            }
        } catch (IllegalArgumentException ex) {
            throw LocalApiException.badRequest("API 地址格式不正确");
        }
        return baseUrl;
    }

    public static boolean isLocalBaseUrl(String baseUrl) {
        try {
            URI uri = URI.create(trimToEmpty(baseUrl));
            String host = uri.getHost();
            if (host == null) {
                return false;
            }
            String normalized = host.toLowerCase(Locale.ROOT);
            return normalized.equals("localhost")
                    || normalized.equals("127.0.0.1")
                    || normalized.equals("::1")
                    || normalized.equals("[::1]");
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private String resolveSource() {
        FileConfig file = readFile();
        if (!file.isEmpty()) {
            return "file";
        }
        if (!propertyApiKey.isBlank()
                || !propertyBaseUrl.isBlank()
                || !propertyModel.isBlank()
                || !trimToEmpty(environment.get("DEEPSEEK_API_KEY")).isBlank()
                || !trimToEmpty(environment.get("OPENAI_API_KEY")).isBlank()
                || !trimToEmpty(environment.get("DASHSCOPE_API_KEY")).isBlank()
                || !trimToEmpty(environment.get("LLM_API_KEY")).isBlank()
                || !trimToEmpty(environment.get("LLM_BASE_URL")).isBlank()) {
            return "env";
        }
        return "default";
    }

    private FileConfig readFile() {
        if (!Files.isRegularFile(configFile)) {
            return new FileConfig("", "", "");
        }
        try {
            JsonNode root = objectMapper.readTree(Files.readString(configFile, StandardCharsets.UTF_8));
            if (root == null || !root.isObject()) {
                return new FileConfig("", "", "");
            }
            return new FileConfig(
                    trimToEmpty(root.path("baseUrl").asText("")),
                    trimToEmpty(root.path("model").asText("")),
                    trimToEmpty(root.path("apiKey").asText(""))
            );
        } catch (Exception ex) {
            log.warn("[AI] config-read-failed path={} error={}", configFile, ex.getMessage());
            return new FileConfig("", "", "");
        }
    }

    private void writeAtomic(Path target, Object payload) {
        try {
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
        } catch (IOException ex) {
            throw new LocalApiException(HttpStatus.INTERNAL_SERVER_ERROR, "保存大模型配置失败：" + ex.getMessage());
        }
    }

    private static String maskApiKey(String apiKey) {
        if (apiKey == null || apiKey.isBlank()) {
            return null;
        }
        String trimmed = apiKey.trim();
        if (trimmed.length() <= 8) {
            return "已保存（" + trimmed.length() + " 位）";
        }
        return trimmed.substring(0, 4) + "…" + trimmed.substring(trimmed.length() - 4);
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            String trimmed = trimToEmpty(value);
            if (!trimmed.isBlank()) {
                return trimmed;
            }
        }
        return "";
    }

    private static String trimToEmpty(String value) {
        return value == null ? "" : value.trim();
    }

    private record FileConfig(String baseUrl, String model, String apiKey) {
        boolean isEmpty() {
            return baseUrl.isBlank() && model.isBlank() && apiKey.isBlank();
        }
    }
}
