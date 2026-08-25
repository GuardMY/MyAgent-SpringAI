package com.myagent.dao.dto;

import lombok.Data;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 知识库请求/响应 DTO
 */
@Data
public class KnowledgeBaseDTO {

    // ── Create/Update Request ──
    @NotBlank(message = "知识库名称不能为空")
    @Size(max = 255)
    private String name;

    @Size(max = 2000)
    private String description;

    private Integer chunkSize;

    private Integer chunkOverlap;

    /** 分块策略: recursive | fixed | markdown | sentence | paragraph | faq */
    private String chunkStrategy;

    // ── Response ──
    private Long id;
    private String embeddingModel;
    private Integer docCount;
    private Integer chunkCount;
    private String createTime;
    private String updateTime;
}
