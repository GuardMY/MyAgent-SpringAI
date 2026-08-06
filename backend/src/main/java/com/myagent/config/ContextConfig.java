package com.myagent.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 上下文窗口配置
 */
@Data
@Component
@ConfigurationProperties(prefix = "myagent.context")
public class ContextConfig {

    /** 最大Token数 */
    private int maxTokens = 128000;

    /** 保留给模型输出的Buffer Token */
    private int bufferTokens = 4096;

    /** 压缩触发阈值 (0-1, 0.8表示占用80%时触发优化) */
    private double compressionThreshold = 0.8;

    /** 上下文优化策略执行顺序 */
    private List<String> strategies = List.of(
            "preserve-system-prompt",
            "preserve-latest",
            "preserve-high-weight-memory",
            "remove-low-weight-history",
            "remove-duplicates"
    );

    /** 工具结果超过该字符数时不再整段进上下文，改为暂存并按需取回 */
    private int toolResultMaxChars = 4000;

    /** 大工具结果进入上下文时保留的前缀预览字符数 */
    private int toolResultPreviewChars = 1500;

    /** 工具调用对话（不含系统提示）的 Token 水位，超过后清理旧工具结果 */
    private int conversationTokenBudget = 32000;

    /** 清理旧工具结果时始终保留的最近 N 条 */
    private int keepLastToolResults = 2;

    /** 是否生成并透传 prompt_cache_key 等缓存参数 */
    private boolean promptCacheEnabled = true;
}
