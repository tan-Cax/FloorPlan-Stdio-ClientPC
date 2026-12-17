package com.example.clientpc.ai;

public record AiUsage(
        long promptTokens,
        long completionTokens,
        long totalTokens,
        int calls,
        long latencyMs,
        String model
) {
    public static AiUsage zero(String model) {
        return new AiUsage(0, 0, 0, 0, 0, model == null ? "" : model);
    }
}
