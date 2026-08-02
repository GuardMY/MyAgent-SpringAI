package com.myagent.core.llm;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.myagent.config.LlmConfig;
import com.myagent.core.llm.impl.OpenAiLlmClient;
import com.myagent.dao.entity.LlmProviderConfig;
import com.myagent.dao.mapper.LlmProviderConfigMapper;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * LLM客户端工厂
 * 根据配置动态获取对应LLM客户端实例，支持运行时切换
 *
 * v0.1.3: 支持从数据库加载动态配置，所有 OpenAI 兼容接口 (DeepSeek 等) 统一使用 OpenAiLlmClient
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class LlmClientFactory {

    private final LlmConfig llmConfig;
    private final RestClient.Builder restClientBuilder;
    private final LlmProviderConfigMapper llmProviderConfigMapper;

    private final Map<String, BaseLlmClient> clientCache = new ConcurrentHashMap<>();

    @PostConstruct
    public void init() {
        log.info("LLM Client Factory initializing...");
        // 将环境变量中的配置同步到数据库（v0.1.3: 确保 .env 真实值覆盖 DB 占位符）
        syncEnvConfigToDatabase();
        // 从数据库加载所有启用的 LLM 配置
        loadFromDatabase();
        // 确保默认客户端已初始化
        BaseLlmClient defaultClient = getClient(llmConfig.getDefaultProvider());
        log.info("LLM Client Factory initialized. Default provider: {}, model: {}",
                llmConfig.getDefaultProvider(),
                defaultClient != null ? defaultClient.getModelName() : "unknown");
    }

    /**
     * 将环境变量 (DEEPSEEK_API_KEY / DEEPSEEK_BASE_URL / DEEPSEEK_MODEL)
     * 中的真实配置同步到数据库，使前端配置页面显示真实值并应用。
     * 仅在值非空且非占位符默认值时执行同步。
     */
    private void syncEnvConfigToDatabase() {
        LlmConfig.ProviderConfig yamlConfig = llmConfig.getProviders() != null
                ? llmConfig.getProviders().get("deepseek")
                : null;
        if (yamlConfig == null) {
            log.debug("No YAML config for 'deepseek' provider, skipping env-to-DB sync");
            return;
        }

        String envApiKey = yamlConfig.getApiKey();
        String envBaseUrl = yamlConfig.getBaseUrl();
        String envModel = yamlConfig.getModel();

        // 检查是否有实际配置的值（非空且非占位符默认值）
        boolean hasRealConfig = (envApiKey != null && !envApiKey.isBlank()
                && !"sk-your-deepseek-api-key".equals(envApiKey))
                || (envBaseUrl != null && !envBaseUrl.isBlank()
                && !"https://api.deepseek.com".equals(envBaseUrl))
                || (envModel != null && !envModel.isBlank()
                && !"deepseek-chat".equals(envModel));

        if (!hasRealConfig) {
            log.debug("DEEPSEEK env vars are empty or still using placeholder defaults, skipping sync");
            return;
        }

        // 查找数据库中的 deepseek 记录（不限 enabled 状态）
        LlmProviderConfig dbRecord = llmProviderConfigMapper.selectOne(
                new QueryWrapper<LlmProviderConfig>().eq("provider", "deepseek"));

        if (dbRecord != null) {
            // 更新已有记录：仅更新有真实值且与 DB 不同的字段
            boolean updated = false;
            if (envApiKey != null && !envApiKey.isBlank()
                    && !"sk-your-deepseek-api-key".equals(envApiKey)
                    && !envApiKey.equals(dbRecord.getApiKey())) {
                dbRecord.setApiKey(envApiKey);
                updated = true;
            }
            if (envBaseUrl != null && !envBaseUrl.isBlank()
                    && !"https://api.deepseek.com".equals(envBaseUrl)
                    && !envBaseUrl.equals(dbRecord.getBaseUrl())) {
                dbRecord.setBaseUrl(envBaseUrl);
                updated = true;
            }
            if (envModel != null && !envModel.isBlank()
                    && !"deepseek-chat".equals(envModel)
                    && !envModel.equals(dbRecord.getModel())) {
                dbRecord.setModel(envModel);
                updated = true;
            }
            if (updated) {
                llmProviderConfigMapper.updateById(dbRecord);
                log.info("Synced DEEPSEEK env vars to database: model={}, baseUrl={}", envModel, envBaseUrl);
            }
        } else {
            // 插入新记录
            LlmProviderConfig newConfig = new LlmProviderConfig();
            newConfig.setProvider("deepseek");
            newConfig.setApiKey(envApiKey != null && !envApiKey.isBlank()
                    && !"sk-your-deepseek-api-key".equals(envApiKey)
                    ? envApiKey : "sk-your-deepseek-api-key");
            newConfig.setBaseUrl(envBaseUrl != null && !envBaseUrl.isBlank()
                    ? envBaseUrl : "https://api.deepseek.com");
            newConfig.setModel(envModel != null && !envModel.isBlank()
                    && !"deepseek-chat".equals(envModel)
                    ? envModel : "deepseek-chat");
            newConfig.setEnabled(true);
            newConfig.setPreset(true);
            newConfig.setSortOrder(0);
            newConfig.setRemark("从环境变量自动配置");
            llmProviderConfigMapper.insert(newConfig);
            log.info("Created DEEPSEEK DB record from env vars: model={}, baseUrl={}", newConfig.getModel(), newConfig.getBaseUrl());
        }
    }

    /**
     * 从数据库加载所有启用的 LLM 配置并初始化客户端
     */
    private void loadFromDatabase() {
        try {
            List<LlmProviderConfig> dbConfigs = llmProviderConfigMapper.findAllEnabled();
            for (LlmProviderConfig dbConfig : dbConfigs) {
                // 数据库配置注册客户端 (不覆盖已在缓存中的)
                clientCache.computeIfAbsent(dbConfig.getProvider(), provider -> {
                    log.info("Loading LLM provider from DB: {} -> {} @ {}", provider, dbConfig.getModel(), dbConfig.getBaseUrl());
                    return createClientFromDbConfig(dbConfig);
                });
            }
            log.info("Loaded {} LLM provider(s) from database", dbConfigs.size());
        } catch (Exception e) {
            log.warn("Failed to load LLM configs from database, falling back to YAML config: {}", e.getMessage());
            // 数据库加载失败时，回退到 YAML 配置
            if (llmConfig.getProviders() != null) {
                llmConfig.getProviders().keySet().forEach(this::getClient);
            }
        }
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
     * 动态注册新的 LLM 提供商 (前端添加)
     */
    public BaseLlmClient registerProvider(LlmProviderConfig dbConfig) {
        String provider = dbConfig.getProvider();
        BaseLlmClient client = createClientFromDbConfig(dbConfig);
        clientCache.put(provider, client);
        log.info("Registered new LLM provider: {} -> {} @ {}", provider, dbConfig.getModel(), dbConfig.getBaseUrl());
        return client;
    }

    /**
     * 移除缓存的客户端 (前端删除/禁用)
     */
    public void evictClient(String provider) {
        clientCache.remove(provider);
        log.info("Evicted LLM client: {}", provider);
    }

    /**
     * 获取所有已注册的客户端
     */
    public Map<String, BaseLlmClient> getAllClients() {
        // 确保数据库中的配置都已加载
        try {
            List<LlmProviderConfig> dbConfigs = llmProviderConfigMapper.findAllEnabled();
            for (LlmProviderConfig dbConfig : dbConfigs) {
                clientCache.computeIfAbsent(dbConfig.getProvider(), p -> createClientFromDbConfig(dbConfig));
            }
        } catch (Exception e) {
            log.debug("Could not refresh providers from DB: {}", e.getMessage());
        }
        return Map.copyOf(clientCache);
    }

    /**
     * 从数据库配置创建客户端
     */
    private BaseLlmClient createClientFromDbConfig(LlmProviderConfig dbConfig) {
        LlmConfig.ProviderConfig providerConfig = new LlmConfig.ProviderConfig();
        providerConfig.setApiKey(dbConfig.getApiKey());
        providerConfig.setBaseUrl(dbConfig.getBaseUrl());
        providerConfig.setModel(dbConfig.getModel());
        return createOpenAiCompatibleClient(dbConfig.getProvider(), providerConfig);
    }

    /**
     * 从 YAML 配置创建客户端 (回退用)
     */
    private BaseLlmClient createClient(String provider) {
        LlmConfig.ProviderConfig config = llmConfig.getProviders() != null
                ? llmConfig.getProviders().get(provider)
                : null;

        if (config != null) {
            log.info("Creating LLM client from YAML config: {} -> {}", provider, config.getModel());
            return createOpenAiCompatibleClient(provider, config);
        }

        // YAML 中没有时尝试从数据库查找
        LlmProviderConfig dbConfig = llmProviderConfigMapper.findByProvider(provider);
        if (dbConfig != null) {
            log.info("Creating LLM client from DB config: {} -> {}", provider, dbConfig.getModel());
            return createClientFromDbConfig(dbConfig);
        }

        log.warn("No config found for provider '{}', creating with default settings", provider);
        LlmConfig.ProviderConfig fallback = new LlmConfig.ProviderConfig();
        fallback.setApiKey("");
        fallback.setBaseUrl("https://api.openai.com");
        fallback.setModel("gpt-4o");
        return createOpenAiCompatibleClient(provider, fallback);
    }

    /**
     * 创建 OpenAI 兼容客户端
     * 所有 OpenAI 兼容接口 (DeepSeek、OpenAI、硅基流动 等) 统一使用此类
     */
    private BaseLlmClient createOpenAiCompatibleClient(String provider, LlmConfig.ProviderConfig config) {
        return new OpenAiLlmClient(config, restClientBuilder) {
            @Override
            public String getProviderName() {
                return provider;
            }
        };
    }
}
