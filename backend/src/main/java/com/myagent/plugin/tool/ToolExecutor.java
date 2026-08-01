package com.myagent.plugin.tool;

import java.util.Map;

/**
 * 工具执行器顶层接口 — 预留扩展
 * 所有工具实现此接口，支持参数校验、调用日志、限流熔断
 */
public interface ToolExecutor {

    /**
     * 执行工具
     * @param parameters 调用参数
     * @return 执行结果
     */
    ToolResult execute(Map<String, Object> parameters);

    /**
     * 校验参数是否合法
     * @param parameters 调用参数
     * @return 校验结果 (含错误信息)
     */
    ValidationResult validate(Map<String, Object> parameters);

    /**
     * 获取工具定义
     */
    ToolDefinition getDefinition();

    /**
     * 获取执行器名称
     */
    String getName();

    /**
     * 工具执行结果
     */
    record ToolResult(boolean success, String content, String errorMessage, long durationMs) {

        public static ToolResult ok(String content, long durationMs) {
            return new ToolResult(true, content, null, durationMs);
        }

        public static ToolResult fail(String errorMessage, long durationMs) {
            return new ToolResult(false, null, errorMessage, durationMs);
        }
    }

    /**
     * 参数校验结果
     */
    record ValidationResult(boolean valid, String errorMessage) {

        public static ValidationResult ok() { return new ValidationResult(true, null); }

        public static ValidationResult fail(String msg) { return new ValidationResult(false, msg); }
    }
}
