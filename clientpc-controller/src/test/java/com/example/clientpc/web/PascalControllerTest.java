package com.example.clientpc.web;

import com.example.clientpc.api.pascal.PascalOpenResult;
import com.example.clientpc.api.pascal.PascalUseCase;
import com.example.clientpc.common.ApiResponse;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PascalControllerTest {

    @Test
    void openDelegatesToPascalUseCase() {
        PascalUseCase pascal = mock(PascalUseCase.class);
        PascalOpenResult result = new PascalOpenResult(
                "http://pascal.localhost:1234/project/fps-p1",
                "p1",
                "fps-p1",
                "/tmp/p1/pascal.scene.json",
                10,
                4,
                1,
                1,
                1
        );
        when(pascal.open("p1")).thenReturn(result);

        PascalController controller = new PascalController(pascal);
        ApiResponse<PascalOpenResult> response = controller.open("p1");

        assertThat(response.success()).isTrue();
        assertThat(response.data()).isSameAs(result);
        verify(pascal).open("p1");
    }
}
