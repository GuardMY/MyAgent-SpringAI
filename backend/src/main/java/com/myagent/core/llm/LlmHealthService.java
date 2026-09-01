package com.myagent.core.llm;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

/**
 * LLM 健康检查服务。
 *
 * 健康检查仅由前端主动请求触发，完成后通过 Spring Event 推送 SSE 更新。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LlmHealthService {

    private final LlmClientFactory llmClientFactory;
    private final ApplicationEventPublisher eventPublisher;

    public void refreshAll() {
        llmClientFactory.getAllClients().forEach((name, client) -> {
            log.debug("Refreshing health status: provider={}", name);
            refreshWithEvent(client);
        });
    }

    private void refreshWithEvent(BaseLlmClient client) {
        client.refreshHealthAsync(() -> {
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
