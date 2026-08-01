package com.myagent.plugin.mq;

/**
 * RocketMQ消息消费者接口 — 预留扩展
 *
 * 功能：
 * - 集群消费/广播消费
 * - 顺序消费
 * - 消费重试
 * - 死信队列
 *
 * 当前使用EventBus作为内存实现，
 * 后续替换为RocketMQ DefaultRocketMQListenerContainer实现。
 */
public interface MqConsumer {

    /**
     * 订阅消息
     * @param topic   消息主题
     * @param handler 消息处理器
     */
    void subscribe(String topic, MessageHandler handler);

    /**
     * 订阅带标签的消息
     * @param topic   消息主题
     * @param tag     消息标签 (支持 * 通配)
     * @param handler 消息处理器
     */
    void subscribe(String topic, String tag, MessageHandler handler);

    /**
     * 取消订阅
     * @param topic 消息主题
     */
    void unsubscribe(String topic);

    /**
     * 消息处理器
     */
    @FunctionalInterface
    interface MessageHandler {
        /**
         * 处理消息
         * @param message 消息内容
         * @return 消费结果
         */
        ConsumeResult handle(String message);
    }

    /**
     * 消费结果
     */
    enum ConsumeResult {
        /** 消费成功 */
        SUCCESS,
        /** 消费失败，稍后重试 */
        RECONSUME_LATER
    }
}
