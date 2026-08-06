package com.myagent.core.llm;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.Map;

/**
 * LLM统一参数封装
 * 所有模型共用一套参数规范，差异化参数通过扩展字段适配
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class LlmParam {

    /** 模型名称 */
    private String model;

    /** 温度 (0-2, 越高越随机) */
    @Builder.Default
    private Double temperature = 0.7;

    /** 核采样 (0-1, 控制词汇多样性) */
    @Builder.Default
    private Double topP = 1.0;

    /** 最大输出Token数 */
    @Builder.Default
    private Integer maxTokens = 4096;

    /** 超时毫秒 */
    @Builder.Default
    private Long timeout = 60000L;

    /** 是否流式输出 */
    @Builder.Default
    private Boolean stream = false;

    /** 系统提示词 */
    private String systemPrompt;

    /** 对话历史消息 */
    private List<Map<String, String>> messages;

    /** 工具定义列表 (OpenAI function calling 格式) */
    private List<Map<String, Object>> tools;

    /** 工具选择策略: auto | none | required | {"type":"function","function":{"name":"xxx"}} */
    @Builder.Default
    private String toolChoice = "auto";

    /** 停止词 */
    private List<String> stop;

    /** 扩展参数 (用于特定模型的差异化参数) */
    private Map<String, Object> extensions;

    /** 稳定缓存键 (OpenAI prompt_cache_key；仅支持的 provider 会透传) */
    private String cacheKey;

    /** 是否在系统提示末尾标记缓存断点 (OpenAI GPT-5.6+ prompt_cache_breakpoint) */
    @Builder.Default
    private Boolean cacheSystemBreakpoint = false;
}
