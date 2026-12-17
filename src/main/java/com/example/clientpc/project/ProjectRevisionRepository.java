package com.example.clientpc.project;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public class ProjectRevisionRepository {

    private static final RowMapper<ProjectRevision> ROW_MAPPER = (rs, rowNum) -> new ProjectRevision(
            rs.getLong("id"),
            rs.getString("project_id"),
            rs.getInt("revision"),
            rs.getString("source"),
            rs.getString("note"),
            rs.getString("annotation_json"),
            rs.getString("calibration_mode"),
            getDouble(rs, "calibration_p1_x"),
            getDouble(rs, "calibration_p1_y"),
            getDouble(rs, "calibration_p2_x"),
            getDouble(rs, "calibration_p2_y"),
            getInteger(rs, "calibration_real_length_mm"),
            getDouble(rs, "mm_per_px"),
            rs.getLong("created_at")
    );

    private final JdbcTemplate jdbc;

    public ProjectRevisionRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(
            String projectId,
            int revision,
            String source,
            String note,
            String annotationJson,
            String calibrationMode,
            Double p1x,
            Double p1y,
            Double p2x,
            Double p2y,
            Integer realLengthMm,
            Double mmPerPx,
            long now
    ) {
        jdbc.update(
                "INSERT INTO project_revisions " +
                        "(project_id, revision, source, note, annotation_json, " +
                        "calibration_mode, calibration_p1_x, calibration_p1_y, " +
                        "calibration_p2_x, calibration_p2_y, calibration_real_length_mm, " +
                        "mm_per_px, created_at) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                projectId,
                revision,
                source,
                note,
                annotationJson,
                calibrationMode,
                p1x,
                p1y,
                p2x,
                p2y,
                realLengthMm,
                mmPerPx,
                now
        );
    }

    public List<ProjectRevision> findByProjectId(String projectId) {
        return jdbc.query(
                "SELECT * FROM project_revisions WHERE project_id = ? ORDER BY id DESC",
                ROW_MAPPER,
                projectId
        );
    }

    public Optional<ProjectRevision> findByIdAndProjectId(long id, String projectId) {
        return jdbc.query(
                "SELECT * FROM project_revisions WHERE id = ? AND project_id = ?",
                ROW_MAPPER,
                id,
                projectId
        ).stream().findFirst();
    }

    public void deleteByProjectId(String projectId) {
        jdbc.update("DELETE FROM project_revisions WHERE project_id = ?", projectId);
    }

    private static Integer getInteger(java.sql.ResultSet rs, String column) throws java.sql.SQLException {
        int value = rs.getInt(column);
        return rs.wasNull() ? null : value;
    }

    private static Double getDouble(java.sql.ResultSet rs, String column) throws java.sql.SQLException {
        double value = rs.getDouble(column);
        return rs.wasNull() ? null : value;
    }
}
