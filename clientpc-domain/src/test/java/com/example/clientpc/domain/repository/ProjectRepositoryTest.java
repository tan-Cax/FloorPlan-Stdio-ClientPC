package com.example.clientpc.domain.repository;

import com.example.clientpc.common.AnnotationDefaults;
import com.example.clientpc.domain.entity.Project;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class ProjectRepositoryTest {

    @TempDir
    Path tempDir;

    private SingleConnectionDataSource dataSource;
    private ProjectRepository repository;

    @BeforeEach
    void setUp() {
        Path database = tempDir.resolve("projects-" + UUID.randomUUID() + ".db");
        dataSource = new SingleConnectionDataSource(
                "jdbc:sqlite:" + database.toAbsolutePath(),
                true
        );
        dataSource.setDriverClassName("org.sqlite.JDBC");
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("""
                CREATE TABLE projects (
                    id                         TEXT PRIMARY KEY,
                    name                       TEXT    NOT NULL,
                    created_at                 INTEGER NOT NULL,
                    updated_at                 INTEGER NOT NULL,
                    plan_file                  TEXT,
                    plan_original_name         TEXT,
                    plan_content_type          TEXT,
                    plan_width                 INTEGER,
                    plan_height                INTEGER,
                    thumbnail_file             TEXT,
                    calibration_mode           TEXT,
                    calibration_p1_x           REAL,
                    calibration_p1_y           REAL,
                    calibration_p2_x           REAL,
                    calibration_p2_y           REAL,
                    calibration_real_length_mm INTEGER,
                    mm_per_px                  REAL,
                    annotation_json            TEXT    NOT NULL DEFAULT '{"nodes":[],"walls":[],"openings":[]}',
                    revision                   INTEGER NOT NULL DEFAULT 0
                )
                """);
        repository = new ProjectRepository(jdbc);
    }

    @AfterEach
    void tearDown() {
        dataSource.close();
    }

    @Test
    void insertCreatesProjectWithDefaultAnnotationAndRevision() {
        repository.insert("p1", "我的项目", 1_000L);

        Project project = repository.findById("p1").orElseThrow();

        assertThat(project.name()).isEqualTo("我的项目");
        assertThat(project.createdAt()).isEqualTo(1_000L);
        assertThat(project.updatedAt()).isEqualTo(1_000L);
        assertThat(project.planFile()).isNull();
        assertThat(project.planWidth()).isNull();
        assertThat(project.mmPerPx()).isNull();
        assertThat(project.annotationJson()).isEqualTo(AnnotationDefaults.EMPTY_ANNOTATION);
        assertThat(project.revision()).isZero();
    }

    @Test
    void findByIdReturnsEmptyForUnknownProject() {
        assertThat(repository.findById("missing")).isEmpty();
    }

    @Test
    void findAllOrdersByUpdatedAtDescending() {
        repository.insert("p1", "First", 1_000L);
        repository.insert("p2", "Second", 2_000L);

        assertThat(repository.findAll()).extracting(Project::id)
                .containsExactly("p2", "p1");

        repository.updateName("p1", "First Updated", 3_000L);

        assertThat(repository.findAll()).extracting(Project::id)
                .containsExactly("p1", "p2");
    }

    @Test
    void updateNameChangesNameAndUpdatedAt() {
        repository.insert("p1", "Old", 1_000L);

        repository.updateName("p1", "New", 2_000L);

        Project project = repository.findById("p1").orElseThrow();
        assertThat(project.name()).isEqualTo("New");
        assertThat(project.updatedAt()).isEqualTo(2_000L);
    }

    @Test
    void updatePlanStoresMetadataAndResetsCalibrationAndAnnotation() {
        repository.insert("p1", "Project", 1_000L);
        repository.updateCalibration(
                "p1", "twoPoint", 0, 0, 10, 0, 1_000, 100.0, 1_500L
        );
        repository.updateAnnotation("p1", "{\"nodes\":[{\"id\":\"n1\"}]}", 4, 1_600L);

        repository.updatePlan(
                "p1",
                "original.jpg",
                "floor.jpg",
                "image/jpeg",
                800,
                600,
                "thumbnail.png",
                2_000L
        );

        Project project = repository.findById("p1").orElseThrow();
        assertThat(project.planFile()).isEqualTo("original.jpg");
        assertThat(project.planOriginalName()).isEqualTo("floor.jpg");
        assertThat(project.planContentType()).isEqualTo("image/jpeg");
        assertThat(project.planWidth()).isEqualTo(800);
        assertThat(project.planHeight()).isEqualTo(600);
        assertThat(project.thumbnailFile()).isEqualTo("thumbnail.png");
        assertThat(project.calibrationMode()).isNull();
        assertThat(project.calibrationP1X()).isNull();
        assertThat(project.calibrationP2Y()).isNull();
        assertThat(project.calibrationRealLengthMm()).isNull();
        assertThat(project.mmPerPx()).isNull();
        assertThat(project.annotationJson()).isEqualTo(AnnotationDefaults.EMPTY_ANNOTATION);
        assertThat(project.revision()).isZero();
        assertThat(project.updatedAt()).isEqualTo(2_000L);
    }

    @Test
    void updateCalibrationPersistsAllTwoPointValues() {
        repository.insert("p1", "Project", 1_000L);

        repository.updateCalibration(
                "p1", "twoPoint", 12.5, 20.5, 112.5, 20.5, 2_000, 20.0, 2_000L
        );

        Project project = repository.findById("p1").orElseThrow();
        assertThat(project.calibrationMode()).isEqualTo("twoPoint");
        assertThat(project.calibrationP1X()).isEqualTo(12.5);
        assertThat(project.calibrationP1Y()).isEqualTo(20.5);
        assertThat(project.calibrationP2X()).isEqualTo(112.5);
        assertThat(project.calibrationP2Y()).isEqualTo(20.5);
        assertThat(project.calibrationRealLengthMm()).isEqualTo(2_000);
        assertThat(project.mmPerPx()).isEqualTo(20.0);
        assertThat(project.updatedAt()).isEqualTo(2_000L);
    }

    @Test
    void updateAnnotationStoresJsonRevisionAndTimestamp() {
        repository.insert("p1", "Project", 1_000L);
        String json = "{\"nodes\":[],\"walls\":[],\"openings\":[],\"meta\":{}}";

        repository.updateAnnotation("p1", json, 3, 2_000L);

        Project project = repository.findById("p1").orElseThrow();
        assertThat(project.annotationJson()).isEqualTo(json);
        assertThat(project.revision()).isEqualTo(3);
        assertThat(project.updatedAt()).isEqualTo(2_000L);
    }

    @Test
    void deleteRemovesProject() {
        repository.insert("p1", "Project", 1_000L);

        repository.delete("p1");

        assertThat(repository.findById("p1")).isEmpty();
        assertThat(repository.findAll()).isEmpty();
    }

    @Test
    void findAllReturnsEmptyListWhenNoProjectsExist() {
        List<Project> projects = repository.findAll();

        assertThat(projects).isEmpty();
    }
}
