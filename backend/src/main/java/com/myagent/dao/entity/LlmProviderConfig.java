package com.myagent.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * LLM 提供商配置实体
 * 支持前端动态添加/编辑/删除 LLM 模型配置
 */
@Data
@TableName("llm_provider_config")
public class LlmProviderConfig {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 提供商名称 (唯一标识, 如 deepseek, openai, ollama 等) */
    private String provider;

    /** API Key (存储时可加密，返回前端时脱敏) */
    private String apiKey;

    /** API Base URL */
    private String baseUrl;

    /** 模型名称 */
    private String model;

    /** 是否启用 */
    private Boolean enabled;

    /** 是否为预置配置 (预置不可删除) */
    private Boolean preset;

    /** 排序顺序 (越小越靠前) */
    private Integer sortOrder;

    /** 备注描述 */
    private String remark;

    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
