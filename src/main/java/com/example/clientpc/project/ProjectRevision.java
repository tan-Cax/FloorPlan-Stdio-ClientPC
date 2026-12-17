package com.example.clientpc.project;

public record ProjectRevision(
        long id,
        String projectId,
        int revision,
        String source,
        String note,
        String annotationJson,
        String calibrationMode,
        Double calibrationP1X,
        Double calibrationP1Y,
        Double calibrationP2X,
        Double calibrationP2Y,
        Integer calibrationRealLengthMm,
        Double mmPerPx,
        long createdAt
) {
}
