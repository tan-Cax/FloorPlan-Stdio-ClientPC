package com.example.clientpc.domain.entity;

public record Project(
        String id,
        String name,
        long createdAt,
        long updatedAt,
        String planFile,
        String planOriginalName,
        String planContentType,
        Integer planWidth,
        Integer planHeight,
        String thumbnailFile,
        String calibrationMode,
        Double calibrationP1X,
        Double calibrationP1Y,
        Double calibrationP2X,
        Double calibrationP2Y,
        Integer calibrationRealLengthMm,
        Double mmPerPx,
        String annotationJson,
        int revision
) {
}
