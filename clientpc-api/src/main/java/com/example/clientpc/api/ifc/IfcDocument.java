package com.example.clientpc.api.ifc;

/**
 * 生成的 IFC 文件内容，由 Controller 负责按附件下载。
 */
public record IfcDocument(String fileName, String contentType, byte[] content) {
}
