package com.example.clientpc.project;

import com.example.clientpc.project.dto.CalibrationRequest;
import com.example.clientpc.project.dto.CalibrationResponse;
import com.example.clientpc.project.dto.CreateProjectRequest;
import com.example.clientpc.project.dto.ProjectDetailResponse;
import com.example.clientpc.project.dto.ProjectRevisionSummary;
import com.example.clientpc.project.dto.ProjectSummaryResponse;
import com.example.clientpc.project.ProjectUseCase;
import com.example.clientpc.project.dto.RenameProjectRequest;
import com.example.clientpc.project.dto.StoredFile;
import com.example.clientpc.common.AnnotationDefaults;
import com.example.clientpc.common.LocalApiException;
import com.example.clientpc.project.Project;
import com.example.clientpc.project.ProjectRepository;
import com.example.clientpc.project.ProjectRevision;
import com.example.clientpc.project.ProjectRevisionRepository;
import com.example.clientpc.project.ProjectStorage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Service
public class ProjectService implements ProjectUseCase {

    private static final Logger log = LoggerFactory.getLogger(ProjectService.class);

    private final ProjectRepository projects;
    private final ProjectStorage storage;
    private final ObjectMapper objectMapper;
    private final ProjectRevisionRepository revisions;

    public ProjectService(ProjectRepository projects, ProjectStorage storage, ObjectMapper objectMapper) {
        this(projects, storage, objectMapper, null);
    }

    @Autowired
    public ProjectService(
            ProjectRepository projects,
            ProjectStorage storage,
            ObjectMapper objectMapper,
            ProjectRevisionRepository revisions
    ) {
        this.projects = projects;
        this.storage = storage;
        this.objectMapper = objectMapper;
        this.revisions = revisions;
    }

    @Override
    public List<ProjectSummaryResponse> list() {
        return projects.findAll().stream().map(this::toSummary).toList();
    }

    @Override
    @Transactional
    public ProjectDetailResponse create(CreateProjectRequest request) {
        String name = request.name().trim();
        String id = UUID.randomUUID().toString().replace("-", "");
        long now = System.currentTimeMillis();
        projects.insert(id, name, now);
        recordRevision("create", id, 0, "create", "创建项目", AnnotationDefaults.EMPTY_ANNOTATION, null, now);
        log.info("[Project] create projectId={} name={}", id, name);
        return detail(id);
    }

    @Override
    public ProjectDetailResponse detail(String id) {
        return toDetail(find(id));
    }

    @Override
    @Transactional
    public ProjectDetailResponse rename(String id, RenameProjectRequest request) {
        find(id);
        projects.updateName(id, request.name().trim(), System.currentTimeMillis());
        return detail(id);
    }

    @Override
    @Transactional
    public void delete(String id) {
        find(id);
        if (revisions != null) {
            revisions.deleteByProjectId(id);
        }
        projects.delete(id);
        storage.deleteProject(id);
        log.info("[Project] delete projectId={}", id);
    }

    @Override
    @Transactional
    public ProjectDetailResponse uploadPlan(String id, MultipartFile file) {
        find(id);
        ProjectStorage.StoredImage stored = storage.savePlan(id, file);
        long now = System.currentTimeMillis();
        projects.updatePlan(
                id,
                stored.fileName(),
                stored.originalName(),
                stored.contentType(),
                stored.width(),
                stored.height(),
                stored.thumbnailFile(),
                now
        );
        if (revisions != null) {
            revisions.deleteByProjectId(id);
        }
        recordRevision("plan", id, 0, "plan", "上传户型图（重置标注与定标）",
                AnnotationDefaults.EMPTY_ANNOTATION, null, now);
        log.info("[Project] upload-plan projectId={} size={}x{} bytes={}",
                id, stored.width(), stored.height(), file.getSize());
        return detail(id);
    }

    @Override
    @Transactional
    public ProjectDetailResponse saveCalibration(String id, CalibrationRequest request) {
        Project record = find(id);

        if (!"twoPoint".equals(request.mode())) {
            throw LocalApiException.badRequest("当前仅支持两点定标");
        }
        double dx = request.p2()[0] - request.p1()[0];
        double dy = request.p2()[1] - request.p1()[1];
        double pixelDistance = Math.hypot(dx, dy);
        if (pixelDistance < 1) {
            throw LocalApiException.badRequest("定标两点距离过近");
        }
        if (request.realLengthMm() > 1_000_000) {
            throw LocalApiException.badRequest("真实长度过大");
        }

        double mmPerPx = request.realLengthMm() / pixelDistance;
        long now = System.currentTimeMillis();
        projects.updateCalibration(
                id,
                request.mode(),
                request.p1()[0],
                request.p1()[1],
                request.p2()[0],
                request.p2()[1],
                request.realLengthMm(),
                mmPerPx,
                now
        );
        Project updated = projects.findById(id).orElse(record);
        recordRevision("calibration", id, record.revision(), "calibration", "保存定标",
                updated.annotationJson() == null ? AnnotationDefaults.EMPTY_ANNOTATION : updated.annotationJson(),
                updated, now);
        log.info("[Project] save-calibration projectId={} realLengthMm={} mmPerPx={}",
                id, request.realLengthMm(), mmPerPx);
        return detail(id);
    }

    @Override
    public String getAnnotation(String id) {
        Project record = find(id);
        String json = record.annotationJson();
        return json == null || json.isBlank() ? AnnotationDefaults.EMPTY_ANNOTATION : json;
    }

    @Override
    @Transactional
    public int saveAnnotation(String id, String annotationJson) {
        return saveAnnotation(id, annotationJson, "save", "保存标注");
    }

    @Override
    @Transactional
    public int saveAnnotation(String id, String annotationJson, String source, String note) {
        Project record = find(id);
        if (annotationJson == null || annotationJson.isBlank()) {
            throw LocalApiException.badRequest("标注数据不能为空");
        }
        if (annotationJson.length() > 5_000_000) {
            throw LocalApiException.payloadTooLarge("标注数据过大");
        }

        try {
            var root = objectMapper.readTree(annotationJson);
            if (root == null || !root.isObject()) {
                throw LocalApiException.badRequest("标注数据必须是 JSON 对象");
            }
        } catch (LocalApiException e) {
            throw e;
        } catch (Exception e) {
            throw LocalApiException.badRequest("标注 JSON 格式不正确");
        }

        int revision = record.revision() + 1;
        long now = System.currentTimeMillis();
        projects.updateAnnotation(id, annotationJson, revision, now);
        String normalizedSource = source == null || source.isBlank() ? "save" : source.trim();
        if (normalizedSource.length() > 40) {
            normalizedSource = normalizedSource.substring(0, 40);
        }
        String normalizedNote = note == null || note.isBlank() ? defaultNote(normalizedSource) : note.trim();
        if (normalizedNote.length() > 200) {
            normalizedNote = normalizedNote.substring(0, 200);
        }
        recordRevision("annotation", id, revision, normalizedSource, normalizedNote, annotationJson, record, now);
        log.info("[Project] save-annotation projectId={} revision={} source={} bytes={}",
                id, revision, normalizedSource, annotationJson.length());
        return revision;
    }

    @Override
    public List<ProjectRevisionSummary> revisions(String id) {
        find(id);
        if (revisions == null) {
            return List.of();
        }
        List<ProjectRevision> records = revisions.findByProjectId(id);
        List<ProjectRevisionSummary> result = new ArrayList<>();
        for (ProjectRevision revision : records) {
            int[] counts = parseCounts(revision.annotationJson());
            result.add(new ProjectRevisionSummary(
                    revision.id(),
                    revision.revision(),
                    revision.source(),
                    revision.note(),
                    revision.createdAt(),
                    counts[0],
                    counts[1],
                    counts[2]
            ));
        }
        return result;
    }

    @Override
    @Transactional
    public ProjectDetailResponse restoreRevision(String id, long revisionId) {
        Project record = find(id);
        if (revisions == null) {
            throw LocalApiException.notFound("历史版本不存在");
        }
        ProjectRevision snapshot = revisions.findByIdAndProjectId(revisionId, id)
                .orElseThrow(() -> LocalApiException.notFound("历史版本不存在"));
        int newRevision = record.revision() + 1;
        long now = System.currentTimeMillis();
        projects.restoreSnapshot(
                id,
                snapshot.annotationJson(),
                snapshot.calibrationMode(),
                snapshot.calibrationP1X(),
                snapshot.calibrationP1Y(),
                snapshot.calibrationP2X(),
                snapshot.calibrationP2Y(),
                snapshot.calibrationRealLengthMm(),
                snapshot.mmPerPx(),
                newRevision,
                now
        );
        recordRevisionFromSnapshot(
                "rollback",
                id,
                newRevision,
                "rollback",
                "回滚到版本 #" + snapshot.revision() + (snapshot.note() == null ? "" : "（" + snapshot.note() + "）"),
                snapshot.annotationJson(),
                snapshot,
                now
        );
        log.info("[Project] restore-revision projectId={} targetRevisionId={} targetRevision={} newRevision={}",
                id, revisionId, snapshot.revision(), newRevision);
        return detail(id);
    }

    private String defaultNote(String source) {
        return switch (source) {
            case "import" -> "导入标注 JSON";
            case "correction" -> "自动修正";
            case "undo" -> "撤销/重做";
            default -> "保存标注";
        };
    }

    private void recordRevision(
            String tag,
            String projectId,
            int revision,
            String source,
            String note,
            String annotationJson,
            Project calibrationSource,
            long now
    ) {
        if (revisions == null) {
            return;
        }
        try {
            revisions.insert(
                    projectId,
                    revision,
                    source,
                    note,
                    annotationJson == null ? AnnotationDefaults.EMPTY_ANNOTATION : annotationJson,
                    calibrationSource == null ? null : calibrationSource.calibrationMode(),
                    calibrationSource == null ? null : calibrationSource.calibrationP1X(),
                    calibrationSource == null ? null : calibrationSource.calibrationP1Y(),
                    calibrationSource == null ? null : calibrationSource.calibrationP2X(),
                    calibrationSource == null ? null : calibrationSource.calibrationP2Y(),
                    calibrationSource == null ? null : calibrationSource.calibrationRealLengthMm(),
                    calibrationSource == null ? null : calibrationSource.mmPerPx(),
                    now
            );
        } catch (Exception ex) {
            log.warn("[Project] revision-record-failed projectId={} tag={} error={}", projectId, tag, ex.getMessage());
        }
    }

    private void recordRevisionFromSnapshot(
            String tag,
            String projectId,
            int revision,
            String source,
            String note,
            String annotationJson,
            ProjectRevision calibrationSource,
            long now
    ) {
        if (revisions == null) {
            return;
        }
        try {
            revisions.insert(
                    projectId,
                    revision,
                    source,
                    note,
                    annotationJson == null ? AnnotationDefaults.EMPTY_ANNOTATION : annotationJson,
                    calibrationSource.calibrationMode(),
                    calibrationSource.calibrationP1X(),
                    calibrationSource.calibrationP1Y(),
                    calibrationSource.calibrationP2X(),
                    calibrationSource.calibrationP2Y(),
                    calibrationSource.calibrationRealLengthMm(),
                    calibrationSource.mmPerPx(),
                    now
            );
        } catch (Exception ex) {
            log.warn("[Project] revision-record-failed projectId={} tag={} error={}", projectId, tag, ex.getMessage());
        }
    }

    private int[] parseCounts(String annotationJson) {
        int[] counts = new int[]{0, 0, 0};
        if (annotationJson == null || annotationJson.isBlank()) {
            return counts;
        }
        try {
            JsonNode root = objectMapper.readTree(annotationJson);
            counts[0] = root.path("walls").isArray() ? root.path("walls").size() : 0;
            counts[1] = root.path("openings").isArray() ? root.path("openings").size() : 0;
            counts[2] = root.path("rooms").isArray() ? root.path("rooms").size() : 0;
        } catch (Exception ignored) {
            // 历史记录中若 JSON 损坏则计数返回 0
        }
        return counts;
    }

    @Override
    public StoredFile planFile(String id) {
        Project record = find(id);
        if (record.planFile() == null) {
            throw LocalApiException.notFound("尚未上传户型图");
        }
        return new StoredFile(
                storage.resolve(id, record.planFile()),
                record.planContentType() == null ? "image/png" : record.planContentType()
        );
    }

    @Override
    public StoredFile thumbnailFile(String id) {
        Project record = find(id);
        if (record.thumbnailFile() == null) {
            return planFile(id);
        }
        return new StoredFile(
                storage.resolve(id, record.thumbnailFile()),
                "image/png"
        );
    }

    private Project find(String id) {
        return projects.findById(id)
                .orElseThrow(() -> LocalApiException.notFound("项目不存在"));
    }

    private ProjectSummaryResponse toSummary(Project record) {
        boolean hasPlan = record.planFile() != null;
        return new ProjectSummaryResponse(
                record.id(),
                record.name(),
                record.createdAt(),
                record.updatedAt(),
                hasPlan ? "/api/projects/" + record.id() + "/thumbnail?v=" + record.updatedAt() : null,
                record.planWidth(),
                record.planHeight(),
                hasPlan,
                record.mmPerPx() != null
        );
    }

    private ProjectDetailResponse toDetail(Project record) {
        boolean hasPlan = record.planFile() != null;
        CalibrationResponse calibration = null;
        if (record.mmPerPx() != null
                && record.calibrationP1X() != null
                && record.calibrationP1Y() != null
                && record.calibrationP2X() != null
                && record.calibrationP2Y() != null
                && record.calibrationRealLengthMm() != null) {
            calibration = new CalibrationResponse(
                    record.calibrationMode(),
                    new double[]{record.calibrationP1X(), record.calibrationP1Y()},
                    new double[]{record.calibrationP2X(), record.calibrationP2Y()},
                    record.calibrationRealLengthMm(),
                    record.mmPerPx()
            );
        }

        return new ProjectDetailResponse(
                record.id(),
                record.name(),
                record.createdAt(),
                record.updatedAt(),
                hasPlan ? "/api/projects/" + record.id() + "/plan?v=" + record.updatedAt() : null,
                hasPlan ? "/api/projects/" + record.id() + "/thumbnail?v=" + record.updatedAt() : null,
                record.planWidth(),
                record.planHeight(),
                hasPlan,
                calibration,
                record.revision()
        );
    }
}
