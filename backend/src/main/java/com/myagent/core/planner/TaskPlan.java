package com.myagent.core.planner;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 任务计划
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TaskPlan {

    /** 计划ID */
    private String id;

    /** 原始用户查询 */
    private String originalQuery;

    /** 任务复杂度: simple / medium / complex */
    private String complexity;

    /** 子任务列表 (有序) */
    private List<SubTask> subTasks;

    /** 执行策略: direct / sequential / parallel */
    @Builder.Default
    private String executionStrategy = "sequential";

    /** 计划状态: created / running / completed / failed */
    @Builder.Default
    private String status = "created";

    /** 汇总结果 */
    private String aggregatedResult;

    /** 总耗时(ms) */
    private long totalDurationMs;
}
