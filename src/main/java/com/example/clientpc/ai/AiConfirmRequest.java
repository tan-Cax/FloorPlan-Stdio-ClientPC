package com.example.clientpc.ai;

import jakarta.validation.constraints.NotNull;

public record AiConfirmRequest(
        @NotNull(message = "缺少确认结果")
        Boolean approve
) {
}
