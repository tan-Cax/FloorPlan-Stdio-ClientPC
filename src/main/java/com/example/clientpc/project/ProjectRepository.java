package com.example.clientpc.project;

import com.example.clientpc.common.AnnotationDefaults;
import com.example.clientpc.project.Project;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;

@Repository
public class ProjectRepository {

    private static final RowMapper<Project> ROW_MAPPER = (rs, rowNum) -> new Project(
            rs.getString("id"),
            rs.getString("name"),
            rs.getLong("created_at"),
            rs.getLong("updated_at"),
            rs.getString("plan_file"),
            rs.getString("plan_original_name"),
            rs.getString("plan_content_type"),
            getInteger(rs, "plan_width"),
            getInteger(rs, "plan_height"),
            rs.getString("thumbnail_file"),
            rs.getString("calibration_mode"),
            getDouble(rs, "calibration_p1_x"),
            getDouble(rs, "calibration_p1_y"),
            getDouble(rs, "calibration_p2_x"),
            getDouble(rs, "calibration_p2_y"),
            getInteger(rs, "calibration_real_length_mm"),
            getDouble(rs, "mm_per_px"),
            rs.getString("annotation_json"),
            rs.getInt("revision")
    );

    private final JdbcTemplate jdbc;

    public ProjectRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<Project> findAll() {
        return jdbc.query(
                "SELECT * FROM projects ORDER BY updated_at DESC",
                ROW_MAPPER
        );
    }

    public Optional<Project> findById(String id) {
        return jdbc.query(
                "SELECT * FROM projects WHERE id = ?",
                ROW_MAPPER,
                id
        ).stream().findFirst();
    }

    public void insert(String id, String name, long now) {
        jdbc.update(
                "INSERT INTO projects (id, name, created_at, updated_at, annotation_json, revision) " +
                        "VALUES (?, ?, ?, ?, ?, 0)",
                id,
                name,
                now,
                now,
                AnnotationDefaults.EMPTY_ANNOTATION
        );
    }

    public void updateName(String id, String name, long now) {
        jdbc.update(
                "UPDATE projects SET name = ?, updated_at = ? WHERE id = ?",
                name,
                now,
                id
        );
    }

    public void updatePlan(String id,
                           String planFile,
                           String originalName,
                           String contentType,
                           int width,
                           int height,
                           String thumbnailFile,
                           long now) {
        jdbc.update(
                "UPDATE projects SET " +
                        "plan_file = ?, plan_original_name = ?, plan_content_type = ?, " +
                        "plan_width = ?, plan_height = ?, thumbnail_file = ?, " +
                        "calibration_mode = NULL, calibration_p1_x = NULL, calibration_p1_y = NULL, " +
                        "calibration_p2_x = NULL, calibration_p2_y = NULL, " +
                        "calibration_real_length_mm = NULL, mm_per_px = NULL, " +
                        "annotation_json = ?, revision = 0, updated_at = ? " +
                        "WHERE id = ?",
                planFile,
                originalName,
                contentType,
                width,
                height,
                thumbnailFile,
                AnnotationDefaults.EMPTY_ANNOTATION,
                now,
                id
        );
    }

    public void updateCalibration(String id,
                                  String mode,
                                  double p1x,
                                  double p1y,
                                  double p2x,
                                  double p2y,
                                  int realLengthMm,
                                  double mmPerPx,
                                  long now) {
        jdbc.update(
                "UPDATE projects SET " +
                        "calibration_mode = ?, calibration_p1_x = ?, calibration_p1_y = ?, " +
                        "calibration_p2_x = ?, calibration_p2_y = ?, " +
                        "calibration_real_length_mm = ?, mm_per_px = ?, updated_at = ? " +
                        "WHERE id = ?",
                mode,
                p1x,
                p1y,
                p2x,
                p2y,
                realLengthMm,
                mmPerPx,
                now,
                id
        );
    }

    public void updateAnnotation(String id, String annotationJson, int revision, long now) {
        jdbc.update(
                "UPDATE projects SET annotation_json = ?, revision = ?, updated_at = ? WHERE id = ?",
                annotationJson,
                revision,
                now,
                id
        );
    }

    public void restoreSnapshot(
            String id,
            String annotationJson,
            String calibrationMode,
            Double p1x,
            Double p1y,
            Double p2x,
            Double p2y,
            Integer realLengthMm,
            Double mmPerPx,
            int revision,
            long now
    ) {
        jdbc.update(
                "UPDATE projects SET annotation_json = ?, revision = ?, updated_at = ?, " +
                        "calibration_mode = ?, calibration_p1_x = ?, calibration_p1_y = ?, " +
                        "calibration_p2_x = ?, calibration_p2_y = ?, " +
                        "calibration_real_length_mm = ?, mm_per_px = ? WHERE id = ?",
                annotationJson,
                revision,
                now,
                calibrationMode,
                p1x,
                p1y,
                p2x,
                p2y,
                realLengthMm,
                mmPerPx,
                id
        );
    }

    public void delete(String id) {
        jdbc.update("DELETE FROM projects WHERE id = ?", id);
    }

    private static Integer getInteger(ResultSet rs, String column) throws SQLException {
        int value = rs.getInt(column);
        return rs.wasNull() ? null : value;
    }

    private static Double getDouble(ResultSet rs, String column) throws SQLException {
        double value = rs.getDouble(column);
        return rs.wasNull() ? null : value;
    }
}
