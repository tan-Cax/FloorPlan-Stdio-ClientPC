package com.example.clientpc.project.dto;

public record PublishedProject(
        String id,
        String clientProjectId,
        String name,
        String status,
        String planUrl,
        String thumbnailUrl,
        String finalGlbUrl,
        Integer planWidth,
        Integer planHeight,
        int revision,
        long createdAt,
        long updatedAt,
        Long publishedAt,
        String renderHash,
        Long renderUpdatedAt
) {
    public PublishedProject(
            String id,
            String clientProjectId,
            String name,
            String status,
            String planUrl,
            String thumbnailUrl,
            String finalGlbUrl,
            Integer planWidth,
            Integer planHeight,
            int revision,
            long createdAt,
            long updatedAt,
            Long publishedAt
    ) {
        this(
                id, clientProjectId, name, status, planUrl, thumbnailUrl, finalGlbUrl,
                planWidth, planHeight, revision, createdAt, updatedAt, publishedAt, null, null
        );
    }
}
