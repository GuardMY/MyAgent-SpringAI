package com.myagent.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * 记忆模块配置
 */
@Data
@Configuration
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
        private int ttlDays = 7;
        private int maxEntries = 500;
    }

    @Data
    public static class LongTermConfig {
        private int maxEntries = 10000;
        private int archiveThresholdDays = 90;
    }
}
