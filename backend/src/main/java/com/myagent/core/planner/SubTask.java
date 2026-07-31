package com.myagent.core.planner;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 子任务定义
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SubTask {

    /** 子任务ID */
    private String id;

    /** 任务描述 */
    private String description;

    /** 执行状态: pending / running / success / failed / skipped */
    @Builder.Default
    private String status = "pending";

    /** 依赖的其他子任务ID列表 */
    private List<String> dependencies;

    /** 执行结果 */
    private String result;

    /** 错误信息 */
    private String errorMessage;

    /** 重试次数 */
    @Builder.Default
    private int retryCount = 0;

    /** 预估耗时(ms) */
    private long estimatedDurationMs;

    /** 实际耗时(ms) */
    private long actualDurationMs;
}
