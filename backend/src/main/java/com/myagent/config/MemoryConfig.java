package com.myagent.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 记忆模块配置
 */
@Data
@Component
@ConfigurationProperties(prefix = "myagent.memory")
public class MemoryConfig {

    private InstantConfig instant = new InstantConfig();
    private ShortTermConfig shortTerm = new ShortTermConfig();
    private LongTermConfig longTerm = new LongTermConfig();

    @Data
    public static class InstantConfig {
        private int maxSize = 100;
    }

    @Data
    public static class ShortTermConfig {
        /** Maximum persisted conversation messages considered for one context window. */
        private int maxEntries = 500;
    }

    @Data
    public static class LongTermConfig {
        private int maxEntries = 10000;
        private int archiveThresholdDays = 90;
    }
}
