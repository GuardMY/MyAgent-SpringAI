package com.myagent.core.intent;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Map;

/**
 * 意图识别结果
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class IntentResult {

    /** 意图类型 */
    private IntentType intentType;

    /** 置信度 [0, 1] */
    @Builder.Default
    private double confidence = 0.5;

    /** 提取的参数 */
    private Map<String, String> extractedParams;

    /** 是否需要任务规划 */
    @Builder.Default
    private boolean needPlan = false;

    /** 是否需要工具调用 */
    @Builder.Default
    private boolean needTool = false;

    /** 识别来源: rule / llm / cache */
    private String source;

    /** 原始用户输入 */
    private String originalInput;

    /**
     * 创建默认CHAT意图
     */
    public static IntentResult defaultChat(String input) {
        return IntentResult.builder()
                .intentType(IntentType.CHAT)
                .confidence(0.5)
                .needPlan(false)
                .needTool(false)
                .source("default")
                .originalInput(input)
                .build();
    }

    /**
     * 创建高置信度CHAT意图
     */
    public static IntentResult highConfidenceChat(String input, double confidence) {
        return IntentResult.builder()
                .intentType(IntentType.CHAT)
                .confidence(confidence)
                .needPlan(false)
                .needTool(false)
                .source("rule")
                .originalInput(input)
                .build();
    }

    @Override
    public String toString() {
        return String.format("Intent[%s, conf=%.2f, plan=%s, tool=%s, source=%s]",
                intentType, confidence, needPlan, needTool, source);
    }
}
