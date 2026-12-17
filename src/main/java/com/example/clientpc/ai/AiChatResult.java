package com.example.clientpc.ai;

import java.util.List;

public record AiChatResult(
        String status,
        String reply,
        List<AiToolTrace> toolCalls,
        AiUsage usage,
        boolean sceneChanged,
        AiPendingView pending,
        List<AiChatMessage> messages,
        AiUsageSummary usageSummary
) {
}
