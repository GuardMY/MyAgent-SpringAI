package com.myagent.plugin.mq;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * 事件总线 — 预留扩展 (当前基于内存实现)
 *
 * 后续可切换到RocketMQ/Redis Pub-Sub/Kafka：
 * - RocketMQ: 分布式消息队列，支持事务消息、顺序消息
 * - Redis Pub-Sub: 轻量级消息通知
 * - Kafka: 高吞吐量流式事件处理
 *
 * 当前使用内存实现，提供与MQ相同的接口语义，
 * 后续只需替换EventBus实现即可无缝切换到RocketMQ。
 */
@Slf4j
@Component
public class EventBus {

    private final ObjectMapper objectMapper = new ObjectMapper();

    /** 事件监听器: topic → 监听器列表 */
    private final Map<String, List<Consumer<EventEnvelope>>> listeners = new ConcurrentHashMap<>();

    /**
     * 发布事件 (异步)
     * @param topic   事件主题
     * @param payload 事件载荷
     */
    public void publish(String topic, Object payload) {
        EventEnvelope envelope = new EventEnvelope(
                topic,
                payload,
                System.currentTimeMillis()
        );

        List<Consumer<EventEnvelope>> topicListeners = listeners.get(topic);
        if (topicListeners != null && !topicListeners.isEmpty()) {
            for (Consumer<EventEnvelope> listener : topicListeners) {
                try {
                    listener.accept(envelope);
                } catch (Exception e) {
                    log.error("Event handler error: topic={}, error={}", topic, e.getMessage());
                }
            }
            log.debug("Event published: topic={}, listeners={}", topic, topicListeners.size());
        }
    }

    /**
     * 订阅事件
     * @param topic    事件主题
     * @param listener 事件处理器
     * @return 订阅句柄 (用于取消订阅)
     */
    public Subscription subscribe(String topic, Consumer<EventEnvelope> listener) {
        listeners.computeIfAbsent(topic, k -> new CopyOnWriteArrayList<>()).add(listener);
        log.info("Event subscribed: topic={}", topic);
        return new Subscription(topic, listener);
    }

    /**
     * 取消订阅
     */
    public void unsubscribe(Subscription subscription) {
        List<Consumer<EventEnvelope>> topicListeners = listeners.get(subscription.topic);
        if (topicListeners != null) {
            topicListeners.remove(subscription.listener);
            log.info("Event unsubscribed: topic={}", subscription.topic);
        }
    }

    /**
     * 获取所有订阅主题
     */
    public Map<String, Integer> getTopics() {
        Map<String, Integer> result = new ConcurrentHashMap<>();
        listeners.forEach((topic, list) -> result.put(topic, list.size()));
        return result;
    }

    /**
     * 事件信封
     */
    public record EventEnvelope(String topic, Object payload, long timestamp) {

        /**
         * 将载荷反序列化为指定类型
         */
        public <T> T payloadAs(Class<T> type) {
            try {
                ObjectMapper mapper = new ObjectMapper();
                String json = mapper.writeValueAsString(payload);
                return mapper.readValue(json, type);
            } catch (JsonProcessingException e) {
                throw new RuntimeException("Failed to deserialize event payload", e);
            }
        }
    }

    /**
     * 订阅句柄
     */
    public record Subscription(String topic, Consumer<EventEnvelope> listener) {}

    /**
     * 预定义事件主题
     */
    public static final class Topics {
        /** 记忆落库事件 */
        public static final String MEMORY_SAVED = "memory.saved";
        /** 记忆沉淀事件 */
        public static final String MEMORY_CONSOLIDATED = "memory.consolidated";
        /** LLM调用完成事件 */
        public static final String LLM_CALL_COMPLETED = "llm.call.completed";
        /** 任务执行完成事件 */
        public static final String TASK_COMPLETED = "task.completed";
        /** 会话创建事件 */
        public static final String SESSION_CREATED = "session.created";
        /** 用户登录事件 */
        public static final String USER_LOGIN = "user.login";

        private Topics() {}
    }
}
