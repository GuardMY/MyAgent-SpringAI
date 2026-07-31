package com.myagent.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * 任务规划配置
 */
@Data
@Configuration
@ConfigurationProperties(prefix = "myagent.planner")
public class PlannerConfig {

    /** 最大子任务数 */
    private int maxSubtasks = 10;

    /** 每个子任务最大重试次数 */
    private int maxRetriesPerTask = 3;

    /** 默认规划策略: direct / simple / cot */
    private String defaultStrategy = "cot";
}
