package com.example.clientpc.project.dto;

public record ProjectDetailResponse(
        String id,
        String name,
        long createdAt,
        long updatedAt,
        String planUrl,
        String thumbnailUrl,
        Integer planWidth,
        Integer planHeight,
        boolean hasPlan,
        CalibrationResponse calibration,
        int revision
) {
}
