package com.myagent.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 子 Agent 编排配置
 */
@Data
@Component
@ConfigurationProperties(prefix = "myagent.subagent")
public class SubAgentConfig {

    /** 是否启用 run_subagent 工具 */
    private boolean enabled = true;

    /** 子 Agent 最大嵌套层数（主 Agent 为第 0 层），环境变量 MYAGENT_SUBAGENT_MAX_DEPTH 可覆盖 */
    private int maxDepth = 2;

    /** 子 Agent 结果回传主上下文前的最大字符数，超过则先压缩再回传 */
    private int maxReportChars = 3000;

    /** 主 Agent 可传给子 Agent 的上下文最大字符数 */
    private int maxContextChars = 12000;

    /** 子 Agent 最长执行时间(ms) */
    private long maxDurationMs = 120_000;
}
