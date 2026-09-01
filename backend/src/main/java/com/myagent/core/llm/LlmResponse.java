package com.myagent.core.llm;

import java.util.List;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * LLM统一响应
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class LlmResponse {

    /** AI回复内容 (纯文本时) */
    private String content;

    /** 推理内容 (DeepSeek-R1 等推理模型同步响应中的 reasoning_content) */
    private String reasoningContent;

    /** 模型名称 */
    private String model;

    /** 完成原因: stop / length / tool_calls */
    private String finishReason;

    /** Token使用统计 */
    private TokenUsage tokenUsage;

    /** 是否成功 */
    @Builder.Default
    private boolean success = true;

    /** 错误信息 */
    private String errorMessage;

    /** 工具调用列表 (finishReason=tool_calls 时) */
    private List<ToolCall> toolCalls;

    /**
     * LLM 返回的工具调用
     */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ToolCall {
        /** 工具调用ID (用于关联结果) */
        private String id;
        /** 工具名称 */
        private String name;
        /** 参数 JSON 字符串 */
        private String arguments;
    }

    /** 是否有工具调用 */
    public boolean hasToolCalls() {
        return toolCalls != null && !toolCalls.isEmpty();
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TokenUsage {
        private long promptTokens;
        private long completionTokens;
        private long totalTokens;
        /** 从缓存读取的输入 token（OpenAI cached_tokens） */
        @Builder.Default
        private long cachedTokens = 0;
        /** 写入缓存的输入 token（OpenAI cache_write_tokens） */
        @Builder.Default
        private long cacheWriteTokens = 0;
    }

    public static LlmResponse error(String errorMessage) {
        return LlmResponse.builder()
                .success(false)
                .errorMessage(errorMessage)
                .build();
    }
}
