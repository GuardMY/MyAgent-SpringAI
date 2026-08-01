package com.myagent.plugin.mq;

/**
 * RocketMQ消息生产者接口 — 预留扩展
 *
 * 功能：
 * - 同步/异步发送消息
 * - 延迟消息
 * - 事务消息
 * - 顺序消息
 *
 * 当前使用EventBus作为内存实现，
 * 后续替换为RocketMQ RocketMQTemplate实现。
 */
public interface MqProducer {

    /**
     * 发送普通消息
     * @param topic   消息主题
     * @param message 消息内容
     */
    void send(String topic, String message);

    /**
     * 发送带标签的消息
     * @param topic   消息主题
     * @param tag     消息标签 (用于消费端过滤)
     * @param message 消息内容
     */
    void send(String topic, String tag, String message);

    /**
     * 发送延迟消息
     * @param topic     消息主题
     * @param message   消息内容
     * @param delayLevel 延迟级别 (RocketMQ: 1-18)
     */
    void sendDelay(String topic, String message, int delayLevel);

    /**
     * 发送顺序消息
     * @param topic       消息主题
     * @param message     消息内容
     * @param shardingKey 分片键 (相同Key的消息保证顺序)
     */
    void sendOrderly(String topic, String message, String shardingKey);

    /**
     * 异步发送消息
     * @param topic   消息主题
     * @param message 消息内容
     * @param callback 发送结果回调
     */
    void sendAsync(String topic, String message, SendCallback callback);

    /**
     * 发送回调
     */
    interface SendCallback {
        void onSuccess(String msgId);
        void onFailure(Throwable e);
    }
}
