package com.myagent.core.llm;

import reactor.core.publisher.Flux;

import java.util.concurrent.CompletableFuture;

/**
 * LLM客户端抽象基类
 * 所有LLM模型实现此类，支持同步/异步/流式对话
 */
public abstract class BaseLlmClient {

    /** 上次健康检查时间戳 */
    private long lastHealthCheckTime = 0;

    /** 上次健康检查结果 */
    private boolean lastHealthResult = false;

    /** 健康检查缓存TTL (毫秒) */
    private static final long HEALTH_CHECK_TTL_MS = 30_000;

    /**
     * 同步对话
     */
    public abstract LlmResponse chatSync(LlmParam param);

    /**
     * 异步对话
     */
    public CompletableFuture<LlmResponse> chatAsync(LlmParam param) {
        return CompletableFuture.supplyAsync(() -> chatSync(param));
    }

    /**
     * 流式对话 (返回Flux<String>流)
     */
    public abstract Flux<String> chatStream(LlmParam param);

    /**
     * 模型健康校验 (带缓存，30秒内返回缓存结果)
     * @return true 模型可用
     */
    public boolean healthCheck() {
        long now = System.currentTimeMillis();
        if (now - lastHealthCheckTime < HEALTH_CHECK_TTL_MS) {
            return lastHealthResult;
        }
        lastHealthResult = doHealthCheck();
        lastHealthCheckTime = now;
        return lastHealthResult;
    }

    /**
     * 实际执行健康检查 (子类实现)
     */
    protected abstract boolean doHealthCheck();

    /**
     * 强制刷新健康状态 (忽略缓存)
     */
    public boolean healthCheckForce() {
        lastHealthResult = doHealthCheck();
        lastHealthCheckTime = System.currentTimeMillis();
        return lastHealthResult;
    }

    /**
     * 刷新配置 (支持运行时动态更新)
     */
    public abstract void refreshConfig();

    /**
     * 获取当前模型名称
     */
    public abstract String getModelName();

    /**
     * 获取提供商名称
     */
    public abstract String getProviderName();
}
