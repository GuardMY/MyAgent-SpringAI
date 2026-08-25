package com.myagent.core.llm;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * SSE (Server-Sent Events) 广播服务
 * 当 LLM 提供商健康状态变更时，向所有已连接的 SSE 客户端推送更新
 */
@Slf4j
@Service
public class SseBroadcaster {

    private final CopyOnWriteArrayList<SseEmitter> emitters = new CopyOnWriteArrayList<>();
    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * 注册一个新的 SSE 订阅者
     */
    public SseEmitter subscribe() {
        SseEmitter emitter = new SseEmitter(0L); // 0 = 无超时
        emitters.add(emitter);

        emitter.onCompletion(() -> {
            emitters.remove(emitter);
            log.debug("SSE client disconnected (completion): {} remaining", emitters.size());
        });
        emitter.onTimeout(() -> {
            emitters.remove(emitter);
            log.debug("SSE client disconnected (timeout): {} remaining", emitters.size());
        });
        emitter.onError(e -> {
            emitters.remove(emitter);
            log.debug("SSE client disconnected (error): {} remaining", emitters.size());
        });

        log.debug("SSE client connected: {} total", emitters.size());
        return emitter;
    }

    /**
     * 监听健康状态变更事件，广播给所有订阅者
     */
    @Async("healthEventExecutor")
    @EventListener
    public void onHealthStatusChange(HealthStatusChangeEvent event) {
        Map<String, Object> data = Map.of(
                "type", "health_update",
                "provider", event.getProvider(),
                "model", event.getModel(),
                "healthy", event.isHealthy()
        );

        String json;
        try {
            json = objectMapper.writeValueAsString(data);
        } catch (Exception e) {
            log.warn("Failed to serialize health status event", e);
            return;
        }

        int successCount = 0;
        int failCount = 0;

        for (SseEmitter emitter : emitters) {
            try {
                emitter.send(SseEmitter.event()
                        .id(event.getProvider())
                        .name("health-status")
                        .data(json));
                successCount++;
            } catch (IOException e) {
                emitters.remove(emitter);
                failCount++;
                log.debug("Failed to send SSE to client, removed");
            }
        }

        if (successCount > 0 || failCount > 0) {
            log.debug("SSE broadcast: provider={}, healthy={}, sent={}, failed={}",
                    event.getProvider(), event.isHealthy(), successCount, failCount);
        }
    }

    /**
     * 获取当前连接的订阅者数量
     */
    public int getSubscriberCount() {
        return emitters.size();
    }
}
