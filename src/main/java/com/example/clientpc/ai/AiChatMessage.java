package com.example.clientpc.ai;

import java.util.List;

public record AiChatMessage(
        String role,
        String content,
        long createdAt,
        List<AiToolTrace> toolCalls,
        AiUsage usage
) {
    public static AiChatMessage user(String content, long createdAt) {
        return new AiChatMessage("user", content, createdAt, List.of(), null);
    }

    public static AiChatMessage assistant(
            String content,
            long createdAt,
            List<AiToolTrace> toolCalls,
            AiUsage usage
    ) {
        return new AiChatMessage("assistant", content, createdAt, toolCalls == null ? List.of() : toolCalls, usage);
    }
}
