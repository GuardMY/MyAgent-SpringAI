package com.myagent.dao.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 对话请求
 */
@Data
public class ChatRequest {

    /** 会话ID (可选, 不传则创建新会话) */
    private Long sessionId;

    /** 用户消息 */
    @NotBlank(message = "消息内容不能为空")
    private String message;

    /** 模型 (可选, 不传使用默认模型) */
    private String model;

    /** 是否流式返回 */
    private Boolean stream = false;

    /** 用户ID (可选) */
    private String userId = "default";
}
