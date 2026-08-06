package com.myagent.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Agent 工具调用编排的循环/预算/审批配置。
 *
 * 对应 application.yml 中 myagent.tool-calling 节点，
 * 所有字段都可用环境变量覆盖（如 MYAGENT_TOOL_CALLING_MAX_TOTAL_TOKENS）。
 */
@Data
@Component
@ConfigurationProperties(prefix = "myagent.tool-calling")
public class ToolCallingConfig {

    /** 工具调用最大轮次（防止无限循环） */
    private int maxToolRounds = 5;

    /** 单个用户请求最多实际执行的工具数 */
    private int maxToolExecutions = 3;

    /** 相同工具调用序列连续出现多少次后强制终止 */
    private int maxDuplicateRounds = 2;

    /** 连续工具失败上限，超过后跳过工具直接回答 */
    private int maxConsecutiveToolFailures = 3;

    /** 每轮 LLM 调用的最大输出 Token */
    private int perRoundMaxTokens = 4096;

    /** 整个请求累计 LLM token 预算；0 表示不限制 */
    private long maxTotalTokens = 0;

    /** 请求级 wall-clock 超时(ms)；0 表示不限制 */
    private long requestTimeoutMs = 0;

    /** 审批策略：disabled（不拦截）| block-unapproved（未批准即拦截） */
    private String approvalPolicy = "block-unapproved";

    /** 需要审批的工具名列表（与 ToolDefinition.requiresApproval 取并集） */
    private List<String> requiresApprovalTools = new ArrayList<>();

    /** 已批准执行的工具白名单 */
    private List<String> approvedTools = new ArrayList<>();
}
