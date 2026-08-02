package com.myagent.service;

import com.myagent.core.planner.TaskPlan;
import reactor.core.publisher.Flux;

/**
 * 流式对话上下文 — 封装内容流与元数据
 * 供 ChatController 使用：拼接完整 SSE 事件序列
 */
public class StreamContext {

    /** 流式内容 Flux（纯文本块，不含完成事件） */
    private final Flux<String> contentFlux;

    /** 意图类型 */
    private final String intentType;

    /** 意图置信度 */
    private final double intentConfidence;

    /** 任务规划（可能为 null） */
    private final TaskPlan taskPlan;

    /** 实际使用的模型名 */
    private final String effectiveModel;

    public StreamContext(Flux<String> contentFlux, String intentType, double intentConfidence,
                         TaskPlan taskPlan, String effectiveModel) {
        this.contentFlux = contentFlux;
        this.intentType = intentType;
        this.intentConfidence = intentConfidence;
        this.taskPlan = taskPlan;
        this.effectiveModel = effectiveModel;
    }

    public Flux<String> getContentFlux() {
        return contentFlux;
    }

    public String getIntentType() {
        return intentType;
    }

    public double getIntentConfidence() {
        return intentConfidence;
    }

    public TaskPlan getTaskPlan() {
        return taskPlan;
    }

    public String getEffectiveModel() {
        return effectiveModel;
    }
}
