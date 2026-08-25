package com.myagent.core.llm;

import com.myagent.config.LlmConfig;
import com.myagent.core.llm.impl.OpenAiLlmClient;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.util.concurrent.Executor;
import java.util.Map;

/**
 * LLM 客户端工厂。
 *
 * 只使用 myagent.llm 绑定的环境配置创建一个 OpenAI 兼容客户端，不读取
 * 数据库或接受运行时配置覆盖。
 */
@Slf4j
@Component
public class LlmClientFactory {

    private static final String PROVIDER_NAME = "llm";

    private final LlmConfig llmConfig;
    private final RestClient.Builder restClientBuilder;
    private final HttpClient outboundHttpClient;
    private final Executor healthCheckExecutor;
    private BaseLlmClient client;

    public LlmClientFactory(LlmConfig llmConfig, RestClient.Builder restClientBuilder,
                            HttpClient outboundHttpClient,
                            @Qualifier("healthCheckExecutor") Executor healthCheckExecutor) {
        this.llmConfig = llmConfig;
        this.restClientBuilder = restClientBuilder;
        this.outboundHttpClient = outboundHttpClient;
        this.healthCheckExecutor = healthCheckExecutor;
    }

    @PostConstruct
    public void init() {
        client = createClient();
        log.info("LLM Client Factory initialized. provider={}, model={}, baseUrl={}",
                PROVIDER_NAME, client.getModelName(), llmConfig.getBaseUrl());
    }

    /**
     * 获取默认客户端
     */
    public BaseLlmClient getDefaultClient() {
        return client;
    }

    /**
     * 获取所有已注册的客户端
     */
    public Map<String, BaseLlmClient> getAllClients() {
        return Map.of(PROVIDER_NAME, client);
    }

    private BaseLlmClient createClient() {
        return new OpenAiLlmClient(llmConfig, restClientBuilder, outboundHttpClient, healthCheckExecutor) {
            @Override
            public String getProviderName() {
                return PROVIDER_NAME;
            }
        };
    }
}
