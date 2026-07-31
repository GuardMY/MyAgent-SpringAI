package com.myagent.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/**
 * 上下文窗口配置
 */
@Data
@Configuration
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
}
