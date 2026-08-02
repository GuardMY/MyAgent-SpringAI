package com.myagent.config;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * LLM配置属性
 */
@Data
@Component
@ConfigurationProperties(prefix = "myagent.llm")
public class LlmConfig {

    private String defaultProvider = "deepseek";

    private Map<String, ProviderConfig> providers;

    private long timeout = 60000;

    private int maxRetries = 3;

    @Data
    public static class ProviderConfig {
        private String apiKey;
        private String baseUrl;
        private String model;

        /** 返回真实 API Key（内部使用） */
        @JsonIgnore
        public String getApiKey() {
            return apiKey;
        }

        /** 返回脱敏后的 API Key（用于序列化输出） */
        @JsonProperty("apiKey")
        public String getApiKeyMasked() {
            if (apiKey == null || apiKey.isEmpty()) {
                return apiKey;
            }
            if (apiKey.length() <= 8) {
                return "****";
            }
            return apiKey.substring(0, 4) + "****" + apiKey.substring(apiKey.length() - 4);
        }
    }
}
