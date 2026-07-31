package com.myagent.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * 意图识别配置
 */
@Data
@Configuration
@ConfigurationProperties(prefix = "myagent.intent")
public class IntentConfig {

    /** 是否启用意图缓存 */
    private boolean cacheEnabled = true;

    /** 意图缓存TTL(秒) */
    private int cacheTtlSeconds = 300;

    /** 规则匹配优先级阈值 (高于此值直接用规则结果, 不调用LLM) */
    private double rulePriorityThreshold = 0.85;

    /** LLM兜底是否启用 */
    private boolean llmFallbackEnabled = true;
}
