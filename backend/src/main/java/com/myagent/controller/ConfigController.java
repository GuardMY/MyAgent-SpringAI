package com.myagent.controller;

import com.myagent.config.ContextConfig;
import com.myagent.config.IntentConfig;
import com.myagent.config.LlmConfig;
import com.myagent.config.PlannerConfig;
import com.myagent.core.intent.IntentService;
import com.myagent.core.llm.BaseLlmClient;
import com.myagent.core.llm.HealthCheckScheduler;
import com.myagent.core.llm.LlmClientFactory;
import com.myagent.core.llm.SseBroadcaster;
import com.myagent.core.statistics.TokenStatisticsService;
import com.myagent.dao.dto.ApiResponse;
import com.myagent.dao.entity.IntentRecord;
import com.myagent.dao.entity.LlmProviderConfig;
import com.myagent.dao.mapper.IntentRecordMapper;
import com.myagent.dao.mapper.LlmProviderConfigMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 配置管理控制器
 */
@Slf4j
@RestController
@RequestMapping("/api/config")
@RequiredArgsConstructor
@CrossOrigin(origins = "*")
public class ConfigController {

    private final LlmConfig llmConfig;
    private final ContextConfig contextConfig;
    private final IntentConfig intentConfig;
    private final PlannerConfig plannerConfig;
    private final LlmClientFactory llmClientFactory;
    private final IntentRecordMapper intentRecordMapper;
    private final LlmProviderConfigMapper llmProviderConfigMapper;
    private final TokenStatisticsService tokenStatisticsService;
    private final IntentService intentService;
    private final SseBroadcaster sseBroadcaster;
    private final HealthCheckScheduler healthCheckScheduler;

    /**
     * 获取可用LLM模型列表
     * 返回缓存状态（毫秒级），同时触发后台异步健康检查
     */
    @GetMapping("/models")
    public ApiResponse<List<Map<String, Object>>> getModels() {
        List<Map<String, Object>> models = llmClientFactory.getAllClients().entrySet().stream()
                .map(entry -> {
                    Map<String, Object> info = new LinkedHashMap<>();
                    info.put("provider", entry.getKey());
                    info.put("model", entry.getValue().getModelName());
                    // 使用缓存状态，避免阻塞等待真实HTTP健康检查
                    info.put("healthy", entry.getValue().getCachedHealthStatus());
                    // 触发后台异步健康检查（缓存未过期则跳过）
                    entry.getValue().refreshHealthAsync();
                    return info;
                })
                .collect(Collectors.toList());
        return ApiResponse.success(models);
    }

    /**
     * SSE 实时订阅 — 当 LLM 健康状态变更时推送更新
     * 前端通过 EventSource 连接此端点接收实时健康状态
     */
    @GetMapping(value = "/models/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamModels() {
        log.info("SSE subscription requested for model health updates");
        return sseBroadcaster.subscribe();
    }

    /**
     * 获取完整配置
     */
    @GetMapping
    public ApiResponse<Map<String, Object>> getConfig() {
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("llm", llmConfig);
        config.put("context", contextConfig);
        config.put("intent", intentConfig);
        config.put("planner", plannerConfig);
        return ApiResponse.success(config);
    }

    /**
     * 更新LLM配置 (切换默认提供商)
     */
    @PutMapping("/llm")
    public ApiResponse<Void> updateLlmConfig(@RequestBody Map<String, Object> body) {
        String defaultProvider = (String) body.get("defaultProvider");
        if (defaultProvider != null) {
            llmConfig.setDefaultProvider(defaultProvider);
            llmClientFactory.switchDefaultProvider(defaultProvider);
        }
        return ApiResponse.success();
    }

    // ──────────────── LLM 提供商配置 CRUD (v0.1.3) ────────────────

    /**
     * 获取所有 LLM 提供商配置 (从数据库)
     */
    @GetMapping("/providers")
    public ApiResponse<List<LlmProviderConfig>> getProviders() {
        List<LlmProviderConfig> list = llmProviderConfigMapper.selectList(null);
        // 脱敏 API Key
        list.forEach(this::maskApiKey);
        return ApiResponse.success(list);
    }

    /**
     * 新增 LLM 提供商配置
     */
    @PostMapping("/providers")
    public ApiResponse<LlmProviderConfig> addProvider(@RequestBody LlmProviderConfig config) {
        // 校验必填字段
        if (config.getProvider() == null || config.getProvider().isBlank()) {
            return ApiResponse.error(400, "提供商名称不能为空");
        }
        if (config.getBaseUrl() == null || config.getBaseUrl().isBlank()) {
            return ApiResponse.error(400, "Base URL 不能为空");
        }
        if (config.getModel() == null || config.getModel().isBlank()) {
            return ApiResponse.error(400, "模型名称不能为空");
        }

        // 检查是否已存在
        LlmProviderConfig existing = llmProviderConfigMapper.findByProvider(config.getProvider());
        if (existing != null) {
            return ApiResponse.error(409, "提供商 '" + config.getProvider() + "' 已存在");
        }

        config.setId(null);
        config.setPreset(false); // 用户添加的不是预置配置
        config.setEnabled(config.getEnabled() != null ? config.getEnabled() : true);
        config.setSortOrder(config.getSortOrder() != null ? config.getSortOrder() : 99);

        llmProviderConfigMapper.insert(config);

        // 立即注册到客户端工厂，并触发即时健康检查+SSE推送
        if (Boolean.TRUE.equals(config.getEnabled())) {
            BaseLlmClient client = llmClientFactory.registerProvider(config);
            healthCheckScheduler.refreshWithEvent(client);
        }

        maskApiKey(config);
        log.info("LLM provider added: {} -> {}", config.getProvider(), config.getModel());
        return ApiResponse.success(config);
    }

    /**
     * 更新 LLM 提供商配置
     */
    @PutMapping("/providers/{id}")
    public ApiResponse<LlmProviderConfig> updateProvider(@PathVariable Long id,
                                                          @RequestBody LlmProviderConfig config) {
        LlmProviderConfig existing = llmProviderConfigMapper.selectById(id);
        if (existing == null) {
            return ApiResponse.error(404, "配置不存在");
        }

        config.setId(id);
        config.setProvider(existing.getProvider()); // 不允许修改 provider 名称
        config.setPreset(existing.getPreset());

        // 如果 API Key 未被修改 (仍为脱敏格式)，保留原值
        if (config.getApiKey() != null && config.getApiKey().contains("****")) {
            config.setApiKey(existing.getApiKey());
        }

        llmProviderConfigMapper.updateById(config);

        // 重建客户端缓存，并触发即时健康检查+SSE推送
        llmClientFactory.evictClient(existing.getProvider());
        if (Boolean.TRUE.equals(config.getEnabled())) {
            BaseLlmClient client = llmClientFactory.registerProvider(config);
            healthCheckScheduler.refreshWithEvent(client);
        }

        maskApiKey(config);
        log.info("LLM provider updated: {} -> {}", existing.getProvider(), config.getModel());
        return ApiResponse.success(config);
    }

    /**
     * 删除 LLM 提供商配置
     */
    @DeleteMapping("/providers/{id}")
    public ApiResponse<Void> deleteProvider(@PathVariable Long id) {
        LlmProviderConfig existing = llmProviderConfigMapper.selectById(id);
        if (existing == null) {
            return ApiResponse.error(404, "配置不存在");
        }
        if (Boolean.TRUE.equals(existing.getPreset())) {
            return ApiResponse.error(403, "预置配置不可删除，请改为禁用");
        }

        llmProviderConfigMapper.deleteById(id);
        llmClientFactory.evictClient(existing.getProvider());
        log.info("LLM provider deleted: {}", existing.getProvider());
        return ApiResponse.success();
    }

    /**
     * 脱敏 API Key
     */
    private void maskApiKey(LlmProviderConfig config) {
        if (config.getApiKey() == null || config.getApiKey().isEmpty()) {
            return;
        }
        String key = config.getApiKey();
        if (key.length() <= 8) {
            config.setApiKey("****");
        } else {
            config.setApiKey(key.substring(0, 4) + "****" + key.substring(key.length() - 4));
        }
    }

    // ──────────────── 意图配置 ────────────────

    /**
     * 获取意图配置列表
     */
    @GetMapping("/intents")
    public ApiResponse<List<IntentRecord>> getIntents() {
        return ApiResponse.success(intentRecordMapper.findAllEnabled());
    }

    /**
     * 更新意图配置
     */
    @PutMapping("/intents/{id}")
    public ApiResponse<Void> updateIntent(@PathVariable Long id,
                                           @RequestBody IntentRecord record) {
        record.setId(id);
        intentRecordMapper.updateById(record);
        return ApiResponse.success();
    }

    /**
     * 获取Token消耗统计
     */
    @GetMapping("/statistics/tokens")
    public ApiResponse<Map<String, Object>> getTokenStatistics() {
        return ApiResponse.success(tokenStatisticsService.getAllStats());
    }

    /**
     * 获取指定提供商的Token统计
     */
    @GetMapping("/statistics/tokens/{provider}")
    public ApiResponse<Map<String, Object>> getProviderTokenStats(@PathVariable String provider) {
        return ApiResponse.success(tokenStatisticsService.getProviderStats(provider));
    }

    /**
     * 重置Token统计
     */
    @DeleteMapping("/statistics/tokens")
    public ApiResponse<Void> resetTokenStatistics() {
        tokenStatisticsService.reset();
        return ApiResponse.success();
    }

    /**
     * 获取意图缓存统计
     */
    @GetMapping("/intents/cache-stats")
    public ApiResponse<Map<String, Object>> getIntentCacheStats() {
        return ApiResponse.success(intentService.getCacheStats());
    }

    /**
     * 清除意图缓存
     */
    @DeleteMapping("/intents/cache")
    public ApiResponse<Void> clearIntentCache() {
        intentService.clearCache();
        return ApiResponse.success();
    }
}
