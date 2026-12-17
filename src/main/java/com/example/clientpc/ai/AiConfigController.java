package com.example.clientpc.ai;

import com.example.clientpc.common.ApiResponse;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/ai")
public class AiConfigController {

    private final AiConfigService configService;

    public AiConfigController(AiConfigService configService) {
        this.configService = configService;
    }

    @GetMapping("/config")
    public ApiResponse<AiConfigView> getConfig() {
        return ApiResponse.ok(configService.view());
    }

    @PutMapping("/config")
    public ApiResponse<AiConfigView> updateConfig(@Valid @RequestBody AiConfigUpdateRequest request) {
        return ApiResponse.ok("大模型配置已保存", configService.update(request));
    }
}
