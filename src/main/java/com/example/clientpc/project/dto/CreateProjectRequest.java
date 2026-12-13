package com.example.clientpc.project.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CreateProjectRequest(
        @NotBlank(message = "项目名称不能为空")
        @Size(max = 80, message = "项目名称最多 80 个字符")
        String name
) {
}
