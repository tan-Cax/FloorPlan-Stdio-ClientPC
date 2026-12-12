package com.example.clientpc.api.project;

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

    StoredFile planFile(String id);

    StoredFile thumbnailFile(String id);
}
