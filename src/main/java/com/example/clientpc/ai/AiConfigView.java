package com.example.clientpc.ai;

public record AiConfigView(
        String baseUrl,
        String model,
        boolean hasApiKey,
        String apiKeyHint,
        boolean configured,
        String source
) {
}
