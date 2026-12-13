package com.example.clientpc.common;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import static org.assertj.core.api.Assertions.assertThat;

class LocalApiExceptionTest {

    @Test
    void badRequestUsesBadRequestStatus() {
        LocalApiException exception = LocalApiException.badRequest("参数错误");

        assertThat(exception.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(exception.getMessage()).isEqualTo("参数错误");
    }

    @Test
    void notFoundUsesNotFoundStatus() {
        LocalApiException exception = LocalApiException.notFound("项目不存在");

        assertThat(exception.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(exception.getMessage()).isEqualTo("项目不存在");
    }

    @Test
    void payloadTooLargeUsesPayloadTooLargeStatus() {
        LocalApiException exception = LocalApiException.payloadTooLarge("标注数据过大");

        assertThat(exception.getStatus()).isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE);
        assertThat(exception.getMessage()).isEqualTo("标注数据过大");
    }
}
