package com.myagent.core.llm;

import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * LLM客户端抽象基类
 * 所有LLM模型实现此类，支持同步/异步/流式对话
 */
@Slf4j
public abstract class BaseLlmClient {

    private final Executor healthCheckExecutor;

    /** 上次健康检查时间戳 */
    private volatile long lastHealthCheckTime = 0;

    /** 上次健康检查结果 */
    private volatile boolean lastHealthResult = false;

    /** 健康检查缓存TTL (毫秒) — 默认30秒 */
    private static final long HEALTH_CHECK_TTL_MS = 30_000;

    /** 是否正在进行健康检查 (防止并发重复检查) */
    private final AtomicBoolean healthCheckInProgress = new AtomicBoolean(false);

    protected BaseLlmClient() {
        this(Runnable::run);
    }

    protected BaseLlmClient(Executor healthCheckExecutor) {
        this.healthCheckExecutor = healthCheckExecutor;
    }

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
     * 流式对话，并在 provider 返回 token 用量时回调。
     * 默认实现不收集用量；各客户端可覆写以透传真实 usage。
     */
    public Flux<String> chatStream(LlmParam param, Consumer<LlmResponse.TokenUsage> usageSink) {
        return chatStream(param);
    }

    /**
     * 模型健康校验 (带缓存，30秒内返回缓存结果)
     * 首次调用或缓存过期时会发起真实 HTTP 请求（可能较慢）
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
     * 获取缓存的健康状态 — 仅返回上次检查结果，不触发新的 HTTP 请求
     * 适用于 GET API 端点，确保接口毫秒级响应
     * @return 上次健康检查结果，若从未检查过则返回 true (乐观假设)
     */
    public boolean getCachedHealthStatus() {
        return lastHealthResult;
    }

    /**
     * 异步刷新健康状态 (后台执行，不阻塞调用者)
     * 如果已有检查在进行中则跳过，避免并发重复请求
     */
    public void refreshHealthAsync() {
        refreshHealthAsync(null);
    }

    /**
     * 异步刷新健康状态 (后台执行，不阻塞调用者)
     * 如果已有检查在进行中则跳过，避免并发重复请求
     * @param onComplete 完成回调 (无论成功/失败都会调用)，可为 null
     */
    public void refreshHealthAsync(Runnable onComplete) {
        long now = System.currentTimeMillis();
        // 缓存未过期或正在检查中，跳过
        if (now - lastHealthCheckTime < HEALTH_CHECK_TTL_MS
                || !healthCheckInProgress.compareAndSet(false, true)) {
            if (onComplete != null) {
                onComplete.run(); // 仍然回调，让调用者知道当前状态可用
            }
            return;
        }
        CompletableFuture.runAsync(() -> {
            try {
                boolean result = doHealthCheck();
                lastHealthResult = result;
                lastHealthCheckTime = System.currentTimeMillis();
                log.debug("Health check completed: provider={}, healthy={}", getProviderName(), result);
            } catch (Exception e) {
                log.warn("Async health check failed for provider={}: {}", getProviderName(), e.getMessage());
            } finally {
                healthCheckInProgress.set(false);
                if (onComplete != null) {
                    try {
                        onComplete.run();
                    } catch (Exception ex) {
                        log.warn("Health check onComplete callback failed: {}", ex.getMessage());
                    }
                }
            }
        }, healthCheckExecutor);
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
