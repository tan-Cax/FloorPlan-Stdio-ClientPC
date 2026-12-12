package com.example.clientpc.api.project;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record CalibrationRequest(
        @NotBlank(message = "定标方式不能为空")
        String mode,

        @NotNull(message = "p1 不能为空")
        @Size(min = 2, max = 2, message = "p1 必须是 [x, y]")
        double[] p1,

        @NotNull(message = "p2 不能为空")
        @Size(min = 2, max = 2, message = "p2 必须是 [x, y]")
        double[] p2,

        @Min(value = 1, message = "真实长度必须大于 0")
        int realLengthMm
) {
}
