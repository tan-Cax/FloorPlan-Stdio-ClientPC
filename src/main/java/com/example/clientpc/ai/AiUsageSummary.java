package com.example.clientpc.ai;

public record AiUsageSummary(
        long calls,
        long promptTokens,
        long completionTokens,
        long totalTokens
) {
    public static AiUsageSummary zero() {
        return new AiUsageSummary(0, 0, 0, 0);
    }
}
