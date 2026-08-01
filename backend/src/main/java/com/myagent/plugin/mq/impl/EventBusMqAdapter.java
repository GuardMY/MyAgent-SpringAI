package com.myagent.plugin.mq.impl;

import com.myagent.plugin.mq.EventBus;
import com.myagent.plugin.mq.MqConsumer;
import com.myagent.plugin.mq.MqProducer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 基于EventBus的MQ适配器 — 预留扩展
 *
 * 当前基于内存EventBus实现，提供MQ语义的接口。
 * 后续替换为RocketMQ时，只需创建新的RocketMQ实现类，
 * 业务代码无需修改。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class EventBusMqAdapter implements MqProducer, MqConsumer {

    private final EventBus eventBus;

    /** 存储订阅句柄，用于取消订阅 */
    private final Map<String, EventBus.Subscription> subscriptionMap = new ConcurrentHashMap<>();

    // ==================== Producer ====================

    @Override
    public void send(String topic, String message) {
        send(topic, "*", message);
    }

    @Override
    public void send(String topic, String tag, String message) {
        eventBus.publish(topic, Map.of(
                "tag", tag,
                "message", message,
                "timestamp", System.currentTimeMillis()
        ));
        log.debug("MQ message sent: topic={}, tag={}", topic, tag);
    }

    @Override
    public void sendDelay(String topic, String message, int delayLevel) {
        // 简化实现: 延迟通过定时任务实现 (生产环境使用RocketMQ延迟消息)
        log.debug("MQ delay message (level={}): topic={}, message={}", delayLevel, topic,
                message.length() > 100 ? message.substring(0, 100) + "..." : message);

        // 预留: 使用ScheduledExecutorService实现真正的延迟
        eventBus.publish(topic, Map.of(
                "tag", "delay",
                "message", message,
                "delayLevel", delayLevel,
                "timestamp", System.currentTimeMillis()
        ));
    }

    @Override
    public void sendOrderly(String topic, String message, String shardingKey) {
        // 简化实现: EventBus不支持顺序保证 (生产环境使用RocketMQ MessageQueueSelector)
        log.debug("MQ orderly message: topic={}, shardingKey={}", topic, shardingKey);
        eventBus.publish(topic, Map.of(
                "tag", "orderly",
                "message", message,
                "shardingKey", shardingKey,
                "timestamp", System.currentTimeMillis()
        ));
    }

    @Override
    public void sendAsync(String topic, String message, SendCallback callback) {
        try {
            send(topic, message);
            callback.onSuccess("local-" + System.currentTimeMillis());
        } catch (Exception e) {
            callback.onFailure(e);
        }
    }

    // ==================== Consumer ====================

    @Override
    public void subscribe(String topic, MessageHandler handler) {
        subscribe(topic, "*", handler);
    }

    @Override
    public void subscribe(String topic, String tag, MessageHandler handler) {
        String subKey = topic + ":" + tag;
        if (subscriptionMap.containsKey(subKey)) {
            log.warn("Already subscribed: {}", subKey);
            return;
        }

        EventBus.Subscription sub = eventBus.subscribe(topic, envelope -> {
            @SuppressWarnings("unchecked")
            Map<String, Object> payload = (Map<String, Object>) envelope.payload();
            String msgTag = (String) payload.getOrDefault("tag", "*");
            String message = (String) payload.get("message");

            // Tag过滤
            if ("*".equals(tag) || tag.equals(msgTag)) {
                try {
                    MqConsumer.ConsumeResult result = handler.handle(message);
                    if (result == MqConsumer.ConsumeResult.RECONSUME_LATER) {
                        log.warn("Message consume failed, will retry: topic={}, tag={}", topic, msgTag);
                    }
                } catch (Exception e) {
                    log.error("Message handler error: topic={}, tag={}", topic, msgTag, e);
                }
            }
        });

        subscriptionMap.put(subKey, sub);
        log.info("MQ subscribed: topic={}, tag={}", topic, tag);
    }

    @Override
    public void unsubscribe(String topic) {
        String subKey = topic + ":*";
        EventBus.Subscription sub = subscriptionMap.remove(subKey);
        if (sub != null) {
            eventBus.unsubscribe(sub);
        }
        // 也清理带特定tag的订阅
        subscriptionMap.entrySet().removeIf(entry -> {
            if (entry.getKey().startsWith(topic + ":")) {
                eventBus.unsubscribe(entry.getValue());
                return true;
            }
            return false;
        });
        log.info("MQ unsubscribed: topic={}", topic);
    }
}
