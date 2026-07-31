package com.myagent.plugin.tool;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * 工具注册中心 — 预留扩展
 * 管理所有注册的工具，支持动态注册/卸载/发现
 */
@Slf4j
@Component
public class ToolRegistry {

    /** 已注册的工具 */
    private final Map<String, ToolDefinition> tools = new ConcurrentHashMap<>();

    /**
     * 注册工具
     */
    public void register(ToolDefinition tool) {
        tools.put(tool.getName(), tool);
        log.info("Tool registered: {} ({})", tool.getName(), tool.getDescription());
    }

    /**
     * 卸载工具
     */
    public void unregister(String name) {
        tools.remove(name);
        log.info("Tool unregistered: {}", name);
    }

    /**
     * 获取所有已注册工具
     */
    public List<ToolDefinition> getAllTools() {
        return tools.values().stream()
                .filter(ToolDefinition::isEnabled)
                .collect(Collectors.toList());
    }

    /**
     * 获取工具定义
     */
    public ToolDefinition getTool(String name) {
        return tools.get(name);
    }

    /**
     * 获取工具数量
     */
    public int size() {
        return tools.size();
    }
}
