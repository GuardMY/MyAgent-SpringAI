package com.myagent.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import java.util.Map;

/**
 * LLM配置属性
 */
@Data
@Configuration
@ConfigurationProperties(prefix = "myagent.llm")
public class LlmConfig {

    private String defaultProvider = "openai";

    private Map<String, ProviderConfig> providers;

    private long timeout = 60000;

    private int maxRetries = 3;

    @Data
    public static class ProviderConfig {
        private String apiKey;
        private String baseUrl;
        private String model;
    }
}
