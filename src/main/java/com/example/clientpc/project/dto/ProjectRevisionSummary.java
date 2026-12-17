package com.example.clientpc.project.dto;

public record ProjectRevisionSummary(
        long id,
        int revision,
        String source,
        String note,
        long createdAt,
        int wallCount,
        int openingCount,
        int roomCount
) {
}
