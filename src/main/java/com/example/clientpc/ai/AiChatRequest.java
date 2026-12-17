package com.example.clientpc.ai;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record AiChatRequest(
        @NotBlank(message = "请输入修改需求")
        @Size(max = 2000, message = "需求内容不能超过 2000 字")
        String message
) {
}
