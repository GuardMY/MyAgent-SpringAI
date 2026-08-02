package com.myagent.dao.dto;

import lombok.Data;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 知识文档请求/响应 DTO
 */
@Data
public class KnowledgeDocumentDTO {

    // ── Create Request (手动录入) ──
    @NotBlank(message = "文档标题不能为空")
    @Size(max = 500)
    private String title;

    @NotBlank(message = "文档内容不能为空")
    private String content;

    private String fileType;

    // ── Response ──
    private Long id;
    private Long kbId;
    private String fileName;
    private String sourceType;
    private String status;
    private Integer chunkCount;
    private String errorMsg;
    private String createTime;
    private String updateTime;
}
