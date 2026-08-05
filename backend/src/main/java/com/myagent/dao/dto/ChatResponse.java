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

    /** 工具调用记录 (v0.2 新增) */
    private java.util.List<ToolCallInfo> toolCalls;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TokenUsageInfo {
        private long promptTokens;
        private long completionTokens;
        private long totalTokens;
    }

    /**
     * 工具调用信息 (v0.2 新增)
     */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ToolCallInfo {
        /** 工具名称 */
        private String toolName;
        /** 调用参数 */
        private String arguments;
        /** 是否成功 */
        private boolean success;
        /** 耗时(ms) */
        private long durationMs;
        /** 搜索工具是否返回了可直接支持结论的证据；非搜索工具为 null */
        private Boolean evidenceFound;
        /** 搜索工具返回的页面数量；非搜索工具为 null */
        private Integer resultCount;
        /** 搜索工具评估出的高相关页面数量；非搜索工具为 null */
        private Integer relevantCount;
    }
}
