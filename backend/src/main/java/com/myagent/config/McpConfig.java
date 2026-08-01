package com.myagent.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import java.util.List;
import java.util.Map;

/**
 * MCP (Model Context Protocol) 客户端配置 — 对标 Claude MCP / Cursor MCP
 *
 * MCP 是 Anthropic 发布的开放协议，用于 LLM 与外部工具的标准化交互。
 * 本配置管理 MCP Server 的连接信息。
 */
@Data
@Configuration
@ConfigurationProperties(prefix = "myagent.tool.mcp")
public class McpConfig {

    /** 是否启用 MCP 客户端 */
    private boolean enabled = false;

    /** MCP Servers 配置列表 */
    private List<McpServerConfig> servers = List.of();

    /** 全局请求超时(ms) */
    private int timeout = 30000;

    /**
     * 单个 MCP Server 配置
     */
    @Data
    public static class McpServerConfig {
        /** Server 名称 */
        private String name;

        /** 传输方式: stdio | sse */
        private String transport = "stdio";

        /** stdio: 启动命令 */
        private String command;

        /** stdio: 命令参数 */
        private List<String> args = List.of();

        /** SSE: Server URL */
        private String url;

        /** 环境变量 */
        private Map<String, String> env = Map.of();

        /** 是否自动重连 */
        private boolean autoReconnect = true;
    }
}
