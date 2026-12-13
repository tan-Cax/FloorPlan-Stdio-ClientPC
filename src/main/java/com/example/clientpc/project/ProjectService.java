package com.example.clientpc.project;

import com.example.clientpc.project.dto.CalibrationRequest;
import com.example.clientpc.project.dto.CalibrationResponse;
import com.example.clientpc.project.dto.CreateProjectRequest;
import com.example.clientpc.project.dto.ProjectDetailResponse;
import com.example.clientpc.project.dto.ProjectSummaryResponse;
import com.example.clientpc.project.ProjectUseCase;
import com.example.clientpc.project.dto.RenameProjectRequest;
import com.example.clientpc.project.dto.StoredFile;
import com.example.clientpc.common.AnnotationDefaults;
import com.example.clientpc.common.LocalApiException;
import com.example.clientpc.project.Project;
import com.example.clientpc.project.ProjectRepository;
import com.example.clientpc.project.ProjectStorage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.UUID;

@Service
public class ProjectService implements ProjectUseCase {

    private static final Logger log = LoggerFactory.getLogger(ProjectService.class);

    private final ProjectRepository projects;
    private final ProjectStorage storage;
    private final ObjectMapper objectMapper;

    public ProjectService(ProjectRepository projects, ProjectStorage storage, ObjectMapper objectMapper) {
        this.projects = projects;
        this.storage = storage;
        this.objectMapper = objectMapper;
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
        projects.insert(id, name, System.currentTimeMillis());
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
        projects.delete(id);
        storage.deleteProject(id);
        log.info("[Project] delete projectId={}", id);
    }

    @Override
    @Transactional
    public ProjectDetailResponse uploadPlan(String id, MultipartFile file) {
        find(id);
        ProjectStorage.StoredImage stored = storage.savePlan(id, file);
        projects.updatePlan(
                id,
                stored.fileName(),
                stored.originalName(),
                stored.contentType(),
                stored.width(),
                stored.height(),
                stored.thumbnailFile(),
                System.currentTimeMillis()
        );
        log.info("[Project] upload-plan projectId={} size={}x{} bytes={}",
                id, stored.width(), stored.height(), file.getSize());
        return detail(id);
    }

    @Override
    @Transactional
    public ProjectDetailResponse saveCalibration(String id, CalibrationRequest request) {
        find(id);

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
        projects.updateCalibration(
                id,
                request.mode(),
                request.p1()[0],
                request.p1()[1],
                request.p2()[0],
                request.p2()[1],
                request.realLengthMm(),
                mmPerPx,
                System.currentTimeMillis()
        );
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
        projects.updateAnnotation(id, annotationJson, revision, System.currentTimeMillis());
        log.info("[Project] save-annotation projectId={} revision={} bytes={}",
                id, revision, annotationJson.length());
        return revision;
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
