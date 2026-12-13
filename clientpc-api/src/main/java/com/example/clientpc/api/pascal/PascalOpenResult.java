package com.example.clientpc.api.pascal;

public record PascalOpenResult(
        String editorUrl,
        String clientProjectId,
        String pascalProjectId,
        String sceneFile,
        int nodeCount,
        int wallCount,
        int doorCount,
        int windowCount,
        int slabCount
) {
}
