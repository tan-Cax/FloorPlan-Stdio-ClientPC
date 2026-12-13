package com.example.clientpc.project.dto;

import java.nio.file.Path;

/**
 * 供 Controller 输出图片的本地文件描述，不暴露存储实现。
 */
public record StoredFile(Path path, String contentType) {
}
