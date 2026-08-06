package com.myagent.plugin.tool.impl;

import com.myagent.plugin.tool.ToolDefinition;
import com.myagent.plugin.tool.ToolExecutor;
import com.myagent.plugin.tool.ToolResultStore;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.List;

/**
 * 大工具结果按需取回工具 — 对应 ToolResultStore 暂存的结果。
 *
 * 当某个工具结果被截断或清理（上下文只保留了 result_id 和预览）时，
 * 模型可以调用本工具取回完整内容，且每次只取回自己需要的片段。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ToolResultLookupTool implements ToolExecutor {

    private final ToolResultStore toolResultStore;

    private static final String NAME = "tool_result_lookup";
    private static final int DEFAULT_MAX_CHARS = 8000;
    private static final int MAX_MAX_CHARS = 50_000;

    @Override
    public ToolResult execute(Map<String, Object> parameters) {
        long start = System.currentTimeMillis();
        String resultId = (String) parameters.getOrDefault("result_id", "");
        int maxChars = parameters.containsKey("max_chars")
                ? ((Number) parameters.get("max_chars")).intValue()
                : DEFAULT_MAX_CHARS;
        final int effectiveMaxChars = Math.min(Math.max(maxChars, 200), MAX_MAX_CHARS);

        if (resultId == null || resultId.isBlank()) {
            return ToolResult.fail("参数 result_id 不能为空",
                    System.currentTimeMillis() - start);
        }

        return toolResultStore.get(resultId)
                .map(stored -> {
                    String content = stored.content();
                    if (content.length() > effectiveMaxChars) {
                        content = content.substring(0, effectiveMaxChars)
                                + "\n\n...[已按 max_chars 截断，原始长度: "
                                + stored.content().length() + " 字符，可增大 max_chars 或缩小检索范围]";
                    }
                    log.info("ToolResultLookup: id={}, chars={}, duration={}ms",
                            resultId, content.length(), System.currentTimeMillis() - start);
                    return ToolResult.ok(content, System.currentTimeMillis() - start,
                            Map.of("resultId", resultId));
                })
                .orElseGet(() -> ToolResult.fail(
                        "未找到暂存结果 " + resultId + "（可能已过期，30分钟内有效）。"
                                + "请重新执行原始工具获取数据。",
                        System.currentTimeMillis() - start));
    }

    @Override
    public ValidationResult validate(Map<String, Object> parameters) {
        String resultId = (String) parameters.getOrDefault("result_id", "");
        if (resultId == null || resultId.isBlank()) {
            return ValidationResult.fail("参数 result_id 不能为空");
        }
        return ValidationResult.ok();
    }

    @Override
    public ToolDefinition getDefinition() {
        return ToolDefinition.builder()
                .name(NAME)
                .description("""
                        工具结果取回：按 result_id 获取被暂存/截断的工具完整结果。
                        当工具结果以“完整结果已暂存”或“结果已清理”提示给出 result_id 时，
                        如果你需要具体数据细节，调用本工具取回；
                        如果只需要结论，不必调用。""")
                .parametersSchema(Map.of(
                        "type", "object",
                        "properties", Map.of(
                                "result_id", Map.of("type", "string",
                                        "description", "暂存结果ID（形如 tr_xxxxxxxxxxxx）"),
                                "max_chars", Map.of("type", "integer",
                                        "description", "最多取回字符数，默认8000，最大50000")
                        ),
                        "required", List.of("result_id")
                ))
                .category("function")
                .requireAuth(false)
                .enabled(true)
                .timeout(10000)
                .build();
    }

    @Override
    public String getName() {
        return NAME;
    }
}
