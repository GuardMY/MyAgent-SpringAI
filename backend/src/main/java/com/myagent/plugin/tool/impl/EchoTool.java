package com.myagent.plugin.tool.impl;

import com.myagent.plugin.tool.ToolDefinition;
import com.myagent.plugin.tool.ToolExecutor;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 内置工具: Echo回显 (用于调试和健康检查)
 */
@Component
public class EchoTool implements ToolExecutor {

    @Override
    public ToolResult execute(Map<String, Object> parameters) {
        long start = System.currentTimeMillis();
        String message = parameters != null
                ? (String) parameters.getOrDefault("message", "Hello!")
                : "Hello!";
        return ToolResult.ok("Echo: " + message, System.currentTimeMillis() - start);
    }

    @Override
    public ValidationResult validate(Map<String, Object> parameters) {
        return ValidationResult.ok();
    }

    @Override
    public ToolDefinition getDefinition() {
        return ToolDefinition.builder()
                .name("echo")
                .description("回显输入的消息，用于调试和健康检查")
                .parametersSchema(Map.of(
                        "type", "object",
                        "properties", Map.of(
                                "message", Map.of("type", "string",
                                        "description", "需要回显的消息")
                        )
                ))
                .category("function")
                .requireAuth(false)
                .enabled(true)
                .timeout(3000)
                .build();
    }

    @Override
    public String getName() {
        return "echo";
    }
}
