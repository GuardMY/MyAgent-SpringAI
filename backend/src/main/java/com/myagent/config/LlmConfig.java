package com.myagent.config;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * LLM 配置属性。
 *
 * 仅从应用环境配置读取，所有供应商均通过 OpenAI 兼容接口访问。
 */
@Data
@Component
@ConfigurationProperties(prefix = "myagent.llm")
public class LlmConfig {

    private String apiKey;

    private String baseUrl;

    private String model;

    private long timeout = 60000;

    private int maxRetries = 3;

    /** 返回真实 API Key（内部使用）。 */
    @JsonIgnore
    public String getApiKey() {
        return apiKey;
    }

    /** API 输出中始终脱敏。 */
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
