package com.example.clientpc.ai;

import com.example.clientpc.common.ApiResponse;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AiChatControllerTest {

    @Test
    void configEndpointsWrapServiceResults() {
        AiConfigService service = mock(AiConfigService.class);
        AiConfigView view = new AiConfigView(
                "https://api.deepseek.com/v1", "deepseek-chat",
                true, "sk-a…fghi", true, "file"
        );
        when(service.view()).thenReturn(view);
        when(service.update(org.mockito.ArgumentMatchers.any())).thenReturn(view);
        AiConfigController controller = new AiConfigController(service);

        ApiResponse<AiConfigView> get = controller.getConfig();
        ApiResponse<AiConfigView> put = controller.updateConfig(
                new AiConfigUpdateRequest("https://api.deepseek.com/v1", "deepseek-chat", null, null));

        assertThat(get.data()).isSameAs(view);
        assertThat(put.message()).isEqualTo("大模型配置已保存");
        assertThat(put.data()).isSameAs(view);
        verify(service).update(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void chatControllerDelegatesChatConfirmAndClear() {
        AiAgentService service = mock(AiAgentService.class);
        AiChatResult done = new AiChatResult(
                "done", "已完成", List.of(), AiUsage.zero("m"), true, null,
                List.of(), AiUsageSummary.zero());
        AiChatResult confirm = new AiChatResult(
                "confirm_required", null, List.of(), AiUsage.zero("m"), false,
                new AiPendingView("id", "需要确认", List.of(), 1L),
                List.of(), AiUsageSummary.zero());
        AiChatState state = new AiChatState(List.of(), null, AiUsageSummary.zero());
        when(service.chat("p1", "换个地板")).thenReturn(done);
        when(service.confirm("p1", true)).thenReturn(confirm);
        when(service.clear("p1")).thenReturn(state);
        AiChatController controller = new AiChatController(service);

        ApiResponse<AiChatResult> chat = controller.chat("p1", new AiChatRequest("换个地板"));
        ApiResponse<AiChatResult> confirmed = controller.confirm("p1", new AiConfirmRequest(true));
        ApiResponse<AiChatState> cleared = controller.clear("p1");

        assertThat(chat.message()).isEqualTo("AI 修改完成");
        assertThat(chat.data()).isSameAs(done);
        assertThat(confirmed.message()).isEqualTo("操作需要确认");
        assertThat(confirmed.data().pending()).isNotNull();
        assertThat(cleared.message()).isEqualTo("已清空 AI 对话");
        assertThat(cleared.data()).isSameAs(state);
        verify(service).confirm("p1", true);
    }
}
