package com.myagent.service;

import reactor.core.publisher.Flux;

/**
 * 流式对话上下文 — 封装内容流与元数据
 * 供 ChatController 使用：拼接完整 SSE 事件序列
 */
public class StreamContext {

    /** 流式内容 Flux（纯文本块，不含完成事件） */
    private final Flux<String> contentFlux;

    /** 实际使用的模型名 */
    private final String effectiveModel;

    public StreamContext(Flux<String> contentFlux, String effectiveModel) {
        this.contentFlux = contentFlux;
        this.effectiveModel = effectiveModel;
    }

    public Flux<String> getContentFlux() {
        return contentFlux;
    }

    public String getEffectiveModel() {
        return effectiveModel;
    }
}
