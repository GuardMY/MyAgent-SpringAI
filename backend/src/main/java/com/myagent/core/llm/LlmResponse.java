package com.myagent.core.llm;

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

    /** AI回复内容 */
    private String content;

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

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TokenUsage {
        private long promptTokens;
        private long completionTokens;
        private long totalTokens;
    }

    public static LlmResponse error(String errorMessage) {
        return LlmResponse.builder()
                .success(false)
                .errorMessage(errorMessage)
                .build();
    }
}
