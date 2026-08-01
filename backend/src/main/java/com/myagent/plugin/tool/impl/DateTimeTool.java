package com.myagent.plugin.tool.impl;

import com.myagent.plugin.tool.ToolDefinition;
import com.myagent.plugin.tool.ToolExecutor;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Map;

/**
 * 内置工具: 日期时间查询
 */
@Component
public class DateTimeTool implements ToolExecutor {

    @Override
    public ToolResult execute(Map<String, Object> parameters) {
        long start = System.currentTimeMillis();

        String timezone = parameters != null
                ? (String) parameters.getOrDefault("timezone", "Asia/Shanghai")
                : "Asia/Shanghai";
        String format = parameters != null
                ? (String) parameters.getOrDefault("format", "yyyy-MM-dd HH:mm:ss")
                : "yyyy-MM-dd HH:mm:ss";

        try {
            ZoneId zone = ZoneId.of(timezone);
            String result = LocalDateTime.now(zone).format(DateTimeFormatter.ofPattern(format));
            return ToolResult.ok("当前时间(" + timezone + "): " + result,
                    System.currentTimeMillis() - start);
        } catch (Exception e) {
            return ToolResult.fail("时区错误: " + e.getMessage(),
                    System.currentTimeMillis() - start);
        }
    }

    @Override
    public ValidationResult validate(Map<String, Object> parameters) {
        if (parameters != null && parameters.containsKey("timezone")) {
            try {
                ZoneId.of((String) parameters.get("timezone"));
            } catch (Exception e) {
                return ValidationResult.fail("无效时区: " + parameters.get("timezone"));
            }
        }
        return ValidationResult.ok();
    }

    @Override
    public ToolDefinition getDefinition() {
        return ToolDefinition.builder()
                .name("datetime")
                .description("获取当前日期和时间，支持指定时区和输出格式")
                .parametersSchema(Map.of(
                        "type", "object",
                        "properties", Map.of(
                                "timezone", Map.of("type", "string",
                                        "description", "时区，如 Asia/Shanghai"),
                                "format", Map.of("type", "string",
                                        "description", "输出格式，如 yyyy-MM-dd HH:mm:ss")
                        )
                ))
                .category("function")
                .requireAuth(false)
                .enabled(true)
                .timeout(5000)
                .build();
    }

    @Override
    public String getName() {
        return "datetime";
    }
}
