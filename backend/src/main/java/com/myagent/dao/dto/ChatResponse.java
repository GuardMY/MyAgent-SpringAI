package com.myagent.dao.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 对话响应
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChatResponse {

    /** 会话ID */
    private Long sessionId;

    /** 消息ID */
    private Long messageId;

    /** AI回复内容 */
    private String content;

    /** 意图类型 */
    private String intentType;

    /** 意图置信度 */
    private Double intentConfidence;

    /** Token使用情况 */
    private TokenUsageInfo tokenUsage;

    /** 任务计划 (如有) */
    private Object taskPlan;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TokenUsageInfo {
        private long promptTokens;
        private long completionTokens;
        private long totalTokens;
    }
}
