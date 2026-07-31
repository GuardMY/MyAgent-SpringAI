package com.myagent.controller;

import com.myagent.config.ContextConfig;
import com.myagent.config.IntentConfig;
import com.myagent.config.LlmConfig;
import com.myagent.config.PlannerConfig;
import com.myagent.core.llm.LlmClientFactory;
import com.myagent.dao.dto.ApiResponse;
import com.myagent.dao.entity.IntentRecord;
import com.myagent.dao.mapper.IntentRecordMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 配置管理控制器
 */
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

    /**
     * 获取可用LLM模型列表
     */
    @GetMapping("/models")
    public ApiResponse<List<Map<String, Object>>> getModels() {
        List<Map<String, Object>> models = llmClientFactory.getAllClients().entrySet().stream()
                .map(entry -> {
                    Map<String, Object> info = new LinkedHashMap<>();
                    info.put("provider", entry.getKey());
                    info.put("model", entry.getValue().getModelName());
                    info.put("healthy", entry.getValue().healthCheck());
                    return info;
                })
                .collect(Collectors.toList());
        return ApiResponse.success(models);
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
}
