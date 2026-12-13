package com.example.clientpc.web;

import com.example.clientpc.common.LocalApiException;
import org.junit.jupiter.api.Test;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.FieldError;

import java.lang.reflect.Method;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ProxyExceptionHandlerTest {

    private final ProxyExceptionHandler handler = new ProxyExceptionHandler();

    @Test
    void mapsLocalApiExceptionToItsStatusAndMessage() {
        var response = handler.handleLocalApi(LocalApiException.notFound("项目不存在"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(response.getBody())
                .containsEntry("success", false)
                .containsEntry("message", "项目不存在");
    }

    @Test
    void mapsPayloadTooLargeLocalExceptionToItsStatus() {
        var response = handler.handleLocalApi(
                LocalApiException.payloadTooLarge("标注数据过大")
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE);
        assertThat(response.getBody()).containsEntry("message", "标注数据过大");
    }

    @Test
    void mapsValidationErrorToFirstFieldMessage() throws Exception {
        Method method = ProxyExceptionHandlerTest.class
                .getDeclaredMethod("validationTarget", String.class);
        BeanPropertyBindingResult binding = new BeanPropertyBindingResult(new Object(), "request");
        binding.addError(new FieldError("request", "name", "项目名称不能为空"));
        MethodArgumentNotValidException exception = new MethodArgumentNotValidException(
                new MethodParameter(method, 0),
                binding
        );

        var response = handler.handleValidation(exception);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody()).containsEntry("message", "项目名称不能为空");
    }

    @Test
    void mapsUploadLimitToPayloadTooLarge() {
        var response = handler.handleUploadTooLarge(new MaxUploadSizeExceededException(10_000_000L));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE);
        assertThat(response.getBody()).containsEntry("message", "户型图不能超过 10MB");
    }

    @Test
    void mapsServiceConnectionFailureToServiceUnavailable() {
        var response = handler.handleServiceUnavailable(
                new ResourceAccessException("connection refused")
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getBody()).containsEntry("success", false);
    }

    @Test
    void mapsUnexpectedExceptionToInternalServerError() {
        var response = handler.handleOther(new IllegalStateException("boom"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(response.getBody())
                .isInstanceOf(Map.class)
                .containsEntry("message", "电脑端代理服务器内部错误");
    }

    private static void validationTarget(String name) {
        // 仅用于构造 MethodParameter。
    }
}
