package com.example.clientpc.ai;

public interface AiSidecarRunner {

    /**
     * 把请求 JSON 通过标准输入交给 sidecar，返回其标准输出文本（最后一行应为 JSON）。
     */
    String run(String requestJson);
}
