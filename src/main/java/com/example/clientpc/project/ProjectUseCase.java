package com.example.clientpc.project;

import com.example.clientpc.project.dto.CalibrationRequest;
import com.example.clientpc.project.dto.CreateProjectRequest;
import com.example.clientpc.project.dto.ProjectDetailResponse;
import com.example.clientpc.project.dto.ProjectRevisionSummary;
import com.example.clientpc.project.dto.ProjectSummaryResponse;
import com.example.clientpc.project.dto.RenameProjectRequest;
import com.example.clientpc.project.dto.StoredFile;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

public interface ProjectUseCase {

    List<ProjectSummaryResponse> list();

    ProjectDetailResponse create(CreateProjectRequest request);

    ProjectDetailResponse detail(String id);

    ProjectDetailResponse rename(String id, RenameProjectRequest request);

    void delete(String id);

    ProjectDetailResponse uploadPlan(String id, MultipartFile file);

    ProjectDetailResponse saveCalibration(String id, CalibrationRequest request);

    String getAnnotation(String id);

    int saveAnnotation(String id, String annotationJson);

    int saveAnnotation(String id, String annotationJson, String source, String note);

    List<ProjectRevisionSummary> revisions(String id);

    ProjectDetailResponse restoreRevision(String id, long revisionId);

    StoredFile planFile(String id);

    StoredFile thumbnailFile(String id);
}
