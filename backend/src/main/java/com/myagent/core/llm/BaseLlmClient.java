package com.myagent.core.llm;

import reactor.core.publisher.Flux;

import java.util.concurrent.CompletableFuture;

/**
 * LLM客户端顶层接口
 * 所有LLM模型实现此接口，支持同步/异步/流式对话
 */
public interface BaseLlmClient {

    /**
     * 同步对话
     */
    LlmResponse chatSync(LlmParam param);

    /**
     * 异步对话
     */
    CompletableFuture<LlmResponse> chatAsync(LlmParam param);

    /**
     * 流式对话 (返回Flux<String>流)
     */
    Flux<String> chatStream(LlmParam param);

    /**
     * 模型健康校验
     * @return true 模型可用
     */
    boolean healthCheck();

    /**
     * 刷新配置 (支持运行时动态更新)
     */
    void refreshConfig();

    /**
     * 获取当前模型名称
     */
    String getModelName();

    /**
     * 获取提供商名称
     */
    String getProviderName();
}
