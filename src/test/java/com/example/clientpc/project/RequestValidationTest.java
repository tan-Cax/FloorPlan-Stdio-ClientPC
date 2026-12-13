package com.example.clientpc.project;

import com.example.clientpc.project.dto.CalibrationRequest;
import com.example.clientpc.project.dto.CreateProjectRequest;
import com.example.clientpc.project.dto.RenameProjectRequest;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class RequestValidationTest {

    private Validator validator;

    @BeforeEach
    void setUp() {
        validator = Validation.buildDefaultValidatorFactory().getValidator();
    }

    @Test
    void createProjectAcceptsValidNameAndRejectsBlankOrTooLongNames() {
        assertThat(validator.validate(new CreateProjectRequest("我的项目"))).isEmpty();
        assertThat(propertyNames(new CreateProjectRequest("   "))).contains("name");
        assertThat(propertyNames(new CreateProjectRequest("a".repeat(81)))).contains("name");
    }

    @Test
    void renameProjectAcceptsValidNameAndRejectsBlankName() {
        assertThat(validator.validate(new RenameProjectRequest("新名称"))).isEmpty();
        assertThat(propertyNames(new RenameProjectRequest(" "))).contains("name");
    }

    @Test
    void calibrationAcceptsValidTwoPointRequest() {
        CalibrationRequest request = new CalibrationRequest(
                "twoPoint", new double[]{0, 0}, new double[]{10, 0}, 1_000
        );

        assertThat(validator.validate(request)).isEmpty();
    }

    @Test
    void calibrationRejectsBlankMode() {
        CalibrationRequest request = new CalibrationRequest(
                " ", new double[]{0, 0}, new double[]{10, 0}, 1_000
        );

        assertThat(propertyNames(request)).contains("mode");
    }

    @Test
    void calibrationRejectsMissingOrWrongSizedPoints() {
        assertThat(propertyNames(new CalibrationRequest(
                "twoPoint", null, new double[]{10, 0}, 1_000
        ))).contains("p1");

        assertThat(propertyNames(new CalibrationRequest(
                "twoPoint", new double[]{0}, new double[]{10, 0}, 1_000
        ))).contains("p1");

        assertThat(propertyNames(new CalibrationRequest(
                "twoPoint", new double[]{0, 0}, new double[]{10, 0, 0}, 1_000
        ))).contains("p2");
    }

    @Test
    void calibrationRejectsNonPositiveRealLength() {
        CalibrationRequest request = new CalibrationRequest(
                "twoPoint", new double[]{0, 0}, new double[]{10, 0}, 0
        );

        assertThat(propertyNames(request)).contains("realLengthMm");
    }

    private <T> Set<String> propertyNames(T request) {
        return validator.validate(request)
                .stream()
                .map(ConstraintViolation::getPropertyPath)
                .map(Object::toString)
                .collect(java.util.stream.Collectors.toSet());
    }
}
