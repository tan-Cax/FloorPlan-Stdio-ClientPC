package com.example.clientpc.ai;

import java.util.List;

public record AiPendingView(
        String id,
        String message,
        List<AiPendingCall> calls,
        long createdAt
) {
}
