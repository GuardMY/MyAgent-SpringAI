package com.myagent.core.llm;

import org.springframework.context.ApplicationEvent;

/**
 * LLM 提供商健康状态变更事件
 * 当异步健康检查完成时发布（无论状态是否变化），用于 SSE 实时推送
 */
public class HealthStatusChangeEvent extends ApplicationEvent {

    private final String provider;
    private final String model;
    private final boolean healthy;

    public HealthStatusChangeEvent(Object source, String provider, String model, boolean healthy) {
        super(source);
        this.provider = provider;
        this.model = model;
        this.healthy = healthy;
    }

    public String getProvider() {
        return provider;
    }

    public String getModel() {
        return model;
    }

    public boolean isHealthy() {
        return healthy;
    }
}
