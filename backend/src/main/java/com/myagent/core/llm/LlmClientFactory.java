package com.myagent.core.llm;

import com.myagent.config.LlmConfig;
import com.myagent.core.llm.impl.DashScopeLlmClient;
import com.myagent.core.llm.impl.OllamaLlmClient;
import com.myagent.core.llm.impl.OpenAiLlmClient;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * LLM客户端工厂
 * 根据配置动态获取对应LLM客户端实例，支持运行时切换
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class LlmClientFactory {

    private final LlmConfig llmConfig;
    private final RestClient.Builder restClientBuilder;

    private final Map<String, BaseLlmClient> clientCache = new ConcurrentHashMap<>();

    @PostConstruct
    public void init() {
        log.info("LLM Client Factory initialized. Default provider: {}", llmConfig.getDefaultProvider());
        // 预初始化默认客户端
        getClient(llmConfig.getDefaultProvider());
    }

    /**
     * 根据provider名称获取LLM客户端
     */
    public BaseLlmClient getClient(String provider) {
        if (provider == null || provider.isBlank()) {
            provider = llmConfig.getDefaultProvider();
        }
        return clientCache.computeIfAbsent(provider, this::createClient);
    }

    /**
     * 获取默认客户端
     */
    public BaseLlmClient getDefaultClient() {
        return getClient(llmConfig.getDefaultProvider());
    }

    /**
     * 切换默认提供商 (运行时)
     */
    public void switchDefaultProvider(String provider) {
        llmConfig.setDefaultProvider(provider);
        log.info("Switched default LLM provider to: {}", provider);
    }

    /**
     * 移除缓存的客户端 (用于配置刷新后重建)
     */
    public void evictClient(String provider) {
        clientCache.remove(provider);
        log.info("Evicted LLM client: {}", provider);
    }

    /**
     * 获取所有已注册的客户端
     */
    public Map<String, BaseLlmClient> getAllClients() {
        // 确保所有配置的provider都已初始化
        if (llmConfig.getProviders() != null) {
            llmConfig.getProviders().keySet().forEach(this::getClient);
        }
        return Map.copyOf(clientCache);
    }

    private BaseLlmClient createClient(String provider) {
        LlmConfig.ProviderConfig config = llmConfig.getProviders() != null
                ? llmConfig.getProviders().get(provider)
                : null;

        log.info("Creating LLM client for provider: {}", provider);

        return switch (provider.toLowerCase()) {
            case "openai" -> new OpenAiLlmClient(config, restClientBuilder);
            case "dashscope" -> new DashScopeLlmClient(config, restClientBuilder);
            case "ollama" -> new OllamaLlmClient(config, restClientBuilder);
            default -> {
                log.warn("Unknown provider '{}', falling back to OpenAI client", provider);
                yield new OpenAiLlmClient(config, restClientBuilder);
            }
        };
    }
}
