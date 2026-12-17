package com.example.clientpc.ai;

import java.util.List;

public record AiChatState(
        List<AiChatMessage> messages,
        AiPendingView pending,
        AiUsageSummary usage
) {
}
