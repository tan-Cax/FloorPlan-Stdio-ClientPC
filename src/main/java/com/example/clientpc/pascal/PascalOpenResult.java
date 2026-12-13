package com.example.clientpc.pascal;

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
