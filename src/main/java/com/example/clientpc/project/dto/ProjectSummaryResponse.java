package com.example.clientpc.project.dto;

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
