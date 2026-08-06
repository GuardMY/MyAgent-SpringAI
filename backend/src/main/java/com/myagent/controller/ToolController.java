package com.myagent.controller;

import com.myagent.config.ToolCallingConfig;
import com.myagent.dao.dto.ApiResponse;
import com.myagent.plugin.tool.ToolDefinition;
import com.myagent.plugin.tool.ToolExecutor;
import com.myagent.plugin.tool.ToolRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 工具管理控制器
 */
@Slf4j
@RestController
@RequestMapping("/api/tools")
@RequiredArgsConstructor
@CrossOrigin(origins = "*")
public class ToolController {

    private final ToolRegistry toolRegistry;
    private final ToolCallingConfig toolCallingConfig;

    /**
     * 获取所有已注册工具
     */
    @GetMapping
    public ApiResponse<List<ToolDefinition>> getAllTools() {
        return ApiResponse.success(toolRegistry.getAllTools());
    }

    /**
     * 获取工具详情
     */
    @GetMapping("/{name}")
    public ApiResponse<ToolDefinition> getTool(@PathVariable String name) {
        ToolDefinition tool = toolRegistry.getTool(name);
        if (tool == null) {
            return ApiResponse.error(404, "工具不存在: " + name);
        }
        return ApiResponse.success(tool);
    }

    /**
     * 注册工具
     */
    @PostMapping
    public ApiResponse<Void> registerTool(@RequestBody ToolDefinition tool) {
        toolRegistry.register(tool);
        return ApiResponse.success();
    }

    /**
     * 卸载工具
     */
    @DeleteMapping("/{name}")
    public ApiResponse<Void> unregisterTool(@PathVariable String name) {
        toolRegistry.unregister(name);
        return ApiResponse.success();
    }

    /**
     * 获取工具统计
     */
    @GetMapping("/stats")
    public ApiResponse<Map<String, Object>> getStats() {
        List<ToolDefinition> all = toolRegistry.getAllTools();
        long functionCount = all.stream().filter(t -> "function".equals(t.getCategory())).count();
        long apiCount = all.stream().filter(t -> "api".equals(t.getCategory())).count();
        long mcpCount = all.stream().filter(t -> "mcp".equals(t.getCategory())).count();
        return ApiResponse.success(Map.of(
                "total", toolRegistry.size(),
                "executable", toolRegistry.executableCount(),
                "function", functionCount,
                "api", apiCount,
                "mcp", mcpCount
        ));
    }

    /**
     * 执行工具 (预留)
     */
    @PostMapping("/{name}/execute")
    public ApiResponse<Map<String, Object>> executeTool(
            @PathVariable String name,
            @RequestBody Map<String, Object> parameters) {
        ToolExecutor executor = toolRegistry.getExecutor(name);
        if (executor == null) {
            return ApiResponse.error(404, "工具未注册或无可执行实现: " + name);
        }
        ToolDefinition definition = toolRegistry.getTool(name);
        boolean requiresApproval = definition != null && definition.isRequiresApproval()
                || toolCallingConfig.getRequiresApprovalTools().contains(name);
        if (requiresApproval
                && !"disabled".equalsIgnoreCase(toolCallingConfig.getApprovalPolicy())
                && !toolCallingConfig.getApprovedTools().contains(name)) {
            return ApiResponse.error(403, "工具需要审批，已被阻止执行: " + name
                    + "。请将工具加入 myagent.tool-calling.approved-tools 后再试。");
        }
        ToolExecutor.ToolResult result = toolRegistry.executeTool(name, parameters);
        if (result.success()) {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("tool", name);
            data.put("result", result.content());
            data.put("duration_ms", result.durationMs());
            if (!result.metadata().isEmpty()) {
                data.put("metadata", result.metadata());
            }
            return ApiResponse.success(data);
        } else {
            return ApiResponse.error(500, result.errorMessage());
        }
    }

    /**
     * 获取工具调用统计
     */
    @GetMapping("/{name}/stats")
    public ApiResponse<Map<String, Object>> getToolInvocationStats(@PathVariable String name) {
        return ApiResponse.success(toolRegistry.getToolInvocationStats(name));
    }
}
