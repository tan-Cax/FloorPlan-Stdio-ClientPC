package com.example.clientpc.api.project;

public record CalibrationResponse(
        String mode,
        double[] p1,
        double[] p2,
        int realLengthMm,
        double mmPerPx
) {
}
