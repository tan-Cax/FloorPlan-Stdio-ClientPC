package com.example.clientpc.ai;

import com.example.clientpc.common.ApiResponse;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/projects/{id}/ai")
public class AiChatController {

    private final AiAgentService aiAgentService;

    public AiChatController(AiAgentService aiAgentService) {
        this.aiAgentService = aiAgentService;
    }

    @GetMapping("/chat")
    public ApiResponse<AiChatState> state(@PathVariable String id) {
        return ApiResponse.ok(aiAgentService.state(id));
    }

    @PostMapping("/chat")
    public ApiResponse<AiChatResult> chat(@PathVariable String id, @Valid @RequestBody AiChatRequest request) {
        AiChatResult result = aiAgentService.chat(id, request.message());
        String message = "confirm_required".equals(result.status()) ? "操作需要确认" : "AI 修改完成";
        return ApiResponse.ok(message, result);
    }

    @PostMapping("/confirm")
    public ApiResponse<AiChatResult> confirm(@PathVariable String id, @Valid @RequestBody AiConfirmRequest request) {
        AiChatResult result = aiAgentService.confirm(id, request.approve());
        String message = "confirm_required".equals(result.status()) ? "操作需要确认" : "操作已处理";
        return ApiResponse.ok(message, result);
    }

    @DeleteMapping("/chat")
    public ApiResponse<AiChatState> clear(@PathVariable String id) {
        return ApiResponse.ok("已清空 AI 对话", aiAgentService.clear(id));
    }
}
