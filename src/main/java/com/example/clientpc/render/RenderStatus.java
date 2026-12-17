package com.example.clientpc.render;

public record RenderStatus(
        boolean available,
        String renderHash,
        Long bytes,
        Long generatedAt,
        String pascalProjectId,
        boolean stale
) {
    public static RenderStatus unavailable(String pascalProjectId, boolean stale) {
        return new RenderStatus(false, null, null, null, pascalProjectId, stale);
    }
}
