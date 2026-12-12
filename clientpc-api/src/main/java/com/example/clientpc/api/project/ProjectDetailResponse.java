package com.example.clientpc.api.project;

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
