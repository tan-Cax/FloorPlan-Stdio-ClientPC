package com.example.clientpc.api.project;

public record ProjectSummaryResponse(
        String id,
        String name,
        long createdAt,
        long updatedAt,
        String thumbnailUrl,
        Integer planWidth,
        Integer planHeight,
        boolean hasPlan,
        boolean calibrated
) {
}
