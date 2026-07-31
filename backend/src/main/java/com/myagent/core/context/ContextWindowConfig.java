package com.myagent.core.context;

import lombok.Data;

import java.util.HashMap;
import java.util.Map;

/**
 * 上下文窗口配置 — 各模型独立窗口阈值
 */
@Data
public class ContextWindowConfig {

    /** 模型名称 -> 最大上下文Token */
    private static final Map<String, Integer> MODEL_WINDOWS = new HashMap<>();

    static {
        // OpenAI models
        MODEL_WINDOWS.put("gpt-4o", 128000);
        MODEL_WINDOWS.put("gpt-4o-mini", 128000);
        MODEL_WINDOWS.put("gpt-4-turbo", 128000);
        MODEL_WINDOWS.put("gpt-4", 8192);
        MODEL_WINDOWS.put("gpt-3.5-turbo", 16384);

        // DeepSeek models
        MODEL_WINDOWS.put("deepseek-chat", 65536);
        MODEL_WINDOWS.put("deepseek-reasoner", 65536);

        // Qwen (DashScope) models
        MODEL_WINDOWS.put("qwen-max", 32768);
        MODEL_WINDOWS.put("qwen-plus", 131072);
        MODEL_WINDOWS.put("qwen-turbo", 131072);
        MODEL_WINDOWS.put("qwen2.5-72b", 131072);
        MODEL_WINDOWS.put("qwen2.5-32b", 131072);
        MODEL_WINDOWS.put("qwen2.5-14b", 131072);
        MODEL_WINDOWS.put("qwen2.5-7b", 131072);

        // Ollama (common local models)
        MODEL_WINDOWS.put("qwen2.5:7b", 32768);
        MODEL_WINDOWS.put("qwen2.5:14b", 32768);
        MODEL_WINDOWS.put("llama3.1:8b", 131072);
        MODEL_WINDOWS.put("llama3.1:70b", 131072);
        MODEL_WINDOWS.put("mistral:7b", 32768);
        MODEL_WINDOWS.put("yi:34b", 65536);
        MODEL_WINDOWS.put("deepseek-r1:7b", 131072);
        MODEL_WINDOWS.put("deepseek-r1:14b", 131072);
    }

    /**
     * 获取指定模型的最大上下文窗口
     */
    public static int getMaxWindow(String modelName) {
        return MODEL_WINDOWS.getOrDefault(modelName, 8192); // 默认8K
    }

    /**
     * 注册自定义模型窗口
     */
    public static void registerModel(String modelName, int maxTokens) {
        MODEL_WINDOWS.put(modelName, maxTokens);
    }
}
