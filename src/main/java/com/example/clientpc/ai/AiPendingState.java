package com.example.clientpc.ai;

import java.util.List;

/**
 * 待确认的破坏性操作。sidecarStateJson 保存 sidecar 的完整会话状态，供用户确认/拒绝后继续执行。
 */
public record AiPendingState(
        String id,
        String prompt,
        AiPendingView view,
        String sidecarStateJson,
        List<AiToolTrace> trace,
        AiUsage usage,
        boolean sceneChanged,
        long createdAt
) {
}
