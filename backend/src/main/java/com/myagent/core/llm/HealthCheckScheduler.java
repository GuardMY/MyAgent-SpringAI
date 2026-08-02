package com.myagent.core.llm;

import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * LLM 健康检查后台调度器
 * 定时异步刷新所有 LLM 提供商的健康状态，完成后通过 Spring Event 推送 SSE 更新
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class HealthCheckScheduler {

    private final LlmClientFactory llmClientFactory;
    private final ApplicationEventPublisher eventPublisher;

    /**
     * 应用启动 3 秒后执行首次健康检查，预热缓存
     */
    @PostConstruct
    public void warmUp() {
        new Thread(() -> {
            try {
                Thread.sleep(3000); // 等待应用完全启动
                log.info("Starting health check warm-up...");
                llmClientFactory.getAllClients().forEach((name, client) -> {
                    log.info("Pre-warming health status: provider={}, model={}", name, client.getModelName());
                    refreshWithEvent(client);
                });
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, "health-warmup").start();
    }

    /**
     * 每 25 秒后台刷新一次所有提供商的健康状态
     * (缓存 TTL 为 30 秒，提前 5 秒刷新确保缓存永不过期)
     */
    @Scheduled(fixedDelay = 25_000, initialDelay = 35_000)
    public void refreshHealthStatus() {
        log.debug("Scheduled health check refresh triggered");
        llmClientFactory.getAllClients().forEach((name, client) -> {
            log.debug("Refreshing health status: provider={}", name);
            refreshWithEvent(client);
        });
    }

    /**
     * 执行异步健康检查，完成后发布 HealthStatusChangeEvent
     * 供外部（如 ConfigController 更新配置后）直接调用，实现即时 SSE 推送
     */
    public void refreshWithEvent(BaseLlmClient client) {
        client.refreshHealthAsync(() -> {
            // 异步检查完成后，发布 Spring 事件（由 SseBroadcaster 监听并推送 SSE）
            HealthStatusChangeEvent event = new HealthStatusChangeEvent(
                    this,
                    client.getProviderName(),
                    client.getModelName(),
                    client.getCachedHealthStatus()
            );
            eventPublisher.publishEvent(event);
            log.debug("Health status event published: provider={}, healthy={}",
                    client.getProviderName(), client.getCachedHealthStatus());
        });
    }
}
