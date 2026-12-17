package com.example.clientpc.ai;

public record AiToolTrace(
        String name,
        String arguments,
        boolean ok,
        String summary,
        long durationMs
) {
}
