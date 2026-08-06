package com.myagent.plugin.tool.impl;

import com.myagent.plugin.tool.ToolDefinition;
import com.myagent.plugin.tool.ToolExecutor;
import com.myagent.service.SubAgentService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 子 Agent 委派工具 — 主 Agent 用它把独立大任务交给隔离上下文的子 Agent。
 *
 * 核心价值：主上下文只收到压缩后的结果报告，子 Agent 内部的大文件读取、
 * 多轮工具调用不会污染主上下文（context rot / token 膨胀）。
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "myagent.subagent", name = "enabled",
        havingValue = "true", matchIfMissing = true)
public class SubAgentTool implements ToolExecutor {

    private final SubAgentService subAgentService;

    public SubAgentTool(@Lazy SubAgentService subAgentService) {
        this.subAgentService = subAgentService;
    }

    private static final String NAME = "run_subagent";

    @Override
    public ToolResult execute(Map<String, Object> parameters) {
        long start = System.currentTimeMillis();
        String task = (String) parameters.getOrDefault("task", "");
        String context = (String) parameters.getOrDefault("context", "");
        String model = (String) parameters.getOrDefault("model", null);

        if (task == null || task.isBlank()) {
            return ToolResult.fail("参数 task（子任务描述）不能为空",
                    System.currentTimeMillis() - start);
        }

        try {
            SubAgentService.SubAgentResult result = subAgentService.run(
                    task, context, model);
            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("executionStatus", "completed");
            metadata.put("subagentToolCalls", result.toolCalls());
            metadata.put("subagentTokens", result.tokens());
            metadata.put("subagentCompacted", result.compacted());
            return ToolResult.ok(result.content(),
                    System.currentTimeMillis() - start, metadata);
        } catch (IllegalArgumentException e) {
            return ToolResult.fail("子任务参数错误: " + e.getMessage(),
                    System.currentTimeMillis() - start);
        } catch (Exception e) {
            log.error("SubAgent execution failed", e);
            return ToolResult.fail("子 Agent 执行失败: " + e.getMessage(),
                    System.currentTimeMillis() - start);
        }
    }

    @Override
    public ValidationResult validate(Map<String, Object> parameters) {
        String task = (String) parameters.getOrDefault("task", "");
        if (task == null || task.isBlank()) {
            return ValidationResult.fail("参数 task（子任务描述）不能为空");
        }
        return ValidationResult.ok();
    }

    @Override
    public ToolDefinition getDefinition() {
        return ToolDefinition.builder()
                .name(NAME)
                .description("""
                        子 Agent 委派：把独立、耗上下文的大任务（阅读大量文件、多步调研、
                        长文档分析等）交给隔离上下文的子 Agent 执行。
                        子 Agent 只拿到你提供的 task 和 context，结果会以压缩报告形式返回。
                        支持嵌套委派：子 Agent 在未达嵌套上限（默认 2 层）时也可以继续
                        调用 run_subagent 下放更独立的子任务。
                        适合：主上下文已经很长、任务步骤多、或需要读取大文件时使用。
                        不要用本工具处理简单的单步问题。""")
                .parametersSchema(Map.of(
                        "type", "object",
                        "properties", Map.of(
                                "task", Map.of("type", "string",
                                        "description", "子任务描述：目标、约束、需要返回哪些结论/数据"),
                                "context", Map.of("type", "string",
                                        "description", "主 Agent 提炼的任务附加上下文（尽量精炼，不要粘贴完整历史）"),
                                "model", Map.of("type", "string",
                                        "description", "可选：指定子 Agent 使用的模型或提供商")
                        ),
                        "required", List.of("task")
                ))
                .category("function")
                .requireAuth(false)
                .enabled(true)
                .timeout(120000)
                .build();
    }

    @Override
    public String getName() {
        return NAME;
    }
}
