package com.myagent.plugin.tool;

import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 工具注册中心 — 预留扩展
 * 管理所有注册的工具定义和执行器，支持动态注册/卸载/发现/执行
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ToolRegistry {

    /** 已注册的工具定义 */
    private final Map<String, ToolDefinition> tools = new ConcurrentHashMap<>();

    /** 已注册的工具执行器 */
    private final Map<String, ToolExecutor> executors = new ConcurrentHashMap<>();

    private final ToolInvocationLogger invocationLogger;

    /** 自动注册所有Spring容器中的ToolExecutor Bean */
    private final List<ToolExecutor> autoRegisteredExecutors;

    @PostConstruct
    public void init() {
        // 自动注册所有实现了ToolExecutor接口的Bean
        for (ToolExecutor executor : autoRegisteredExecutors) {
            ToolDefinition def = executor.getDefinition();
            tools.put(def.getName(), def);
            executors.put(def.getName(), executor);
            log.info("Auto-registered tool: {} ({})", def.getName(), def.getDescription());
        }
    }

    /**
     * 注册工具定义
     */
    public void register(ToolDefinition tool) {
        tools.put(tool.getName(), tool);
        log.info("Tool registered: {} ({})", tool.getName(), tool.getDescription());
    }

    /**
     * 注册工具定义+执行器
     */
    public void registerWithExecutor(ToolDefinition tool, ToolExecutor executor) {
        tools.put(tool.getName(), tool);
        executors.put(tool.getName(), executor);
        log.info("Tool registered with executor: {}", tool.getName());
    }

    /**
     * 卸载工具
     */
    public void unregister(String name) {
        tools.remove(name);
        executors.remove(name);
        log.info("Tool unregistered: {}", name);
    }

    /**
     * 获取所有已注册工具定义
     */
    public List<ToolDefinition> getAllTools() {
        return tools.values().stream()
                .filter(ToolDefinition::isEnabled)
                .toList();
    }

    /**
     * 获取工具定义
     */
    public ToolDefinition getTool(String name) {
        return tools.get(name);
    }

    /**
     * 获取工具执行器
     */
    public ToolExecutor getExecutor(String name) {
        return executors.get(name);
    }

    /**
     * 执行工具
     * @param name 工具名称
     * @param parameters 调用参数
     * @return 执行结果
     */
    public ToolExecutor.ToolResult executeTool(String name, Map<String, Object> parameters) {
        ToolDefinition definition = tools.get(name);
        if (definition != null && !definition.isEnabled()) {
            return ToolExecutor.ToolResult.fail("工具未启用: " + name, 0);
        }

        ToolExecutor executor = executors.get(name);
        if (executor == null) {
            return ToolExecutor.ToolResult.fail("工具未注册: " + name, 0);
        }

        // 限流检查
        if (!invocationLogger.tryAcquire(name)) {
            return ToolExecutor.ToolResult.fail("工具调用频率超限: " + name, 0);
        }

        // 参数校验
        ToolExecutor.ValidationResult validation = executor.validate(parameters);
        if (!validation.valid()) {
            invocationLogger.recordFailure(name, parameters, validation.errorMessage(), 0);
            return ToolExecutor.ToolResult.fail(validation.errorMessage(), 0);
        }

        // 执行
        long start = System.currentTimeMillis();
        try {
            ToolExecutor.ToolResult result = executor.execute(parameters);
            long duration = System.currentTimeMillis() - start;
            if (result.success()) {
                invocationLogger.recordSuccess(name, parameters, result.content(), duration);
            } else {
                invocationLogger.recordFailure(name, parameters, result.errorMessage(), duration);
            }
            return result;
        } catch (Exception e) {
            long duration = System.currentTimeMillis() - start;
            invocationLogger.recordFailure(name, parameters, e.getMessage(), duration);
            return ToolExecutor.ToolResult.fail("工具执行异常: " + e.getMessage(), duration);
        }
    }

    /**
     * 获取工具调用统计
     */
    public Map<String, Object> getToolInvocationStats(String toolName) {
        return invocationLogger.getToolStats(toolName);
    }

    /**
     * 获取工具数量
     */
    public int size() {
        return tools.size();
    }

    /**
     * 获取有执行器的工具数量
     */
    public long executableCount() {
        return executors.size();
    }
}
