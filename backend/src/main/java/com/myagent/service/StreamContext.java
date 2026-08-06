package com.myagent.service;

import reactor.core.publisher.Flux;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 流式对话上下文 — 封装内容流与元数据
 * 供 ChatController 使用：拼接完整 SSE 事件序列
 */
public class StreamContext {

    /** 流式内容 Flux（纯文本块，不含完成事件） */
    private final Flux<String> contentFlux;

    /** 实际使用的模型名 */
    private final String effectiveModel;

    /** 整个流式请求的 Token 用量（由 LLM 客户端流式回调累计） */
    private final AtomicLong totalTokens;
    private final AtomicLong promptTokens;
    private final AtomicLong completionTokens;
    private final AtomicLong cachedTokens;
    private final AtomicLong cacheWriteTokens;

    public StreamContext(Flux<String> contentFlux, String effectiveModel) {
        this(contentFlux, effectiveModel, new AtomicLong(), new AtomicLong(), new AtomicLong(),
                new AtomicLong(), new AtomicLong());
    }

    public StreamContext(Flux<String> contentFlux, String effectiveModel,
                         AtomicLong promptTokens, AtomicLong completionTokens,
                         AtomicLong totalTokens, AtomicLong cachedTokens,
                         AtomicLong cacheWriteTokens) {
        this.contentFlux = contentFlux;
        this.effectiveModel = effectiveModel;
        this.promptTokens = promptTokens != null ? promptTokens : new AtomicLong();
        this.completionTokens = completionTokens != null ? completionTokens : new AtomicLong();
        this.totalTokens = totalTokens != null ? totalTokens : new AtomicLong();
        this.cachedTokens = cachedTokens != null ? cachedTokens : new AtomicLong();
        this.cacheWriteTokens = cacheWriteTokens != null ? cacheWriteTokens : new AtomicLong();
    }

    public Flux<String> getContentFlux() {
        return contentFlux;
    }

    public String getEffectiveModel() {
        return effectiveModel;
    }

    public long getTotalTokens() {
        return totalTokens.get();
    }

    public long getPromptTokens() {
        return promptTokens.get();
    }

    public long getCompletionTokens() {
        return completionTokens.get();
    }

    public long getCachedTokens() {
        return cachedTokens.get();
    }

    public long getCacheWriteTokens() {
        return cacheWriteTokens.get();
    }
}
