package com.myagent.controller;

import com.myagent.config.ContextConfig;
import com.myagent.config.IntentConfig;
import com.myagent.config.LlmConfig;
import com.myagent.config.PlannerConfig;
import com.myagent.core.intent.IntentService;
import com.myagent.core.llm.LlmClientFactory;
import com.myagent.core.llm.SseBroadcaster;
import com.myagent.core.statistics.TokenStatisticsService;
import com.myagent.dao.dto.ApiResponse;
import com.myagent.dao.entity.IntentRecord;
import com.myagent.dao.mapper.IntentRecordMapper;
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
    private final TokenStatisticsService tokenStatisticsService;
    private final IntentService intentService;
    private final SseBroadcaster sseBroadcaster;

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
     * 更新LLM配置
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
