package com.example.clientpc.ai;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record AiConfigUpdateRequest(
        @NotBlank(message = "请填写大模型 API 地址")
        @Size(max = 500, message = "API 地址不能超过 500 个字符")
        String baseUrl,

        @NotBlank(message = "请填写模型名称")
        @Size(max = 120, message = "模型名称不能超过 120 个字符")
        String model,

        @Size(max = 600, message = "API Key 不能超过 600 个字符")
        String apiKey,

        Boolean clearApiKey
) {
}
