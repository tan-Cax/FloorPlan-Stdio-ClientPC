package com.example.clientpc.common;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ApiResponseTest {

    @Test
    void okWrapsDataWithDefaultMessage() {
        ApiResponse<String> response = ApiResponse.ok("payload");

        assertThat(response.success()).isTrue();
        assertThat(response.message()).isEqualTo("ok");
        assertThat(response.data()).isEqualTo("payload");
    }

    @Test
    void okWithMessageKeepsBothFields() {
        ApiResponse<Integer> response = ApiResponse.ok("已创建", 7);

        assertThat(response.success()).isTrue();
        assertThat(response.message()).isEqualTo("已创建");
        assertThat(response.data()).isEqualTo(7);
    }

    @Test
    void errorHasNoData() {
        ApiResponse<Object> response = ApiResponse.error("失败");

        assertThat(response.success()).isFalse();
        assertThat(response.message()).isEqualTo("失败");
        assertThat(response.data()).isNull();
    }
}
