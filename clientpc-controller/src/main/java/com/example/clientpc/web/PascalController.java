package com.example.clientpc.web;

import com.example.clientpc.api.pascal.PascalOpenResult;
import com.example.clientpc.api.pascal.PascalUseCase;
import com.example.clientpc.common.ApiResponse;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/projects/{id}/pascal")
public class PascalController {

    private final PascalUseCase pascal;

    public PascalController(PascalUseCase pascal) {
        this.pascal = pascal;
    }

    @PostMapping("/open")
    public ApiResponse<PascalOpenResult> open(@PathVariable String id) {
        return ApiResponse.ok("Pascal 已启动", pascal.open(id));
    }
}
