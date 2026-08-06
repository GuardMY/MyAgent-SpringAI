package com.myagent.plugin.tool.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.myagent.config.McpConfig;
import com.myagent.config.McpConfig.McpServerConfig;
import com.myagent.plugin.tool.ToolDefinition;
import com.myagent.plugin.tool.ToolExecutor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.*;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * MCP (Model Context Protocol) 客户端工具 — 对标 Claude MCP / Cursor MCP
 *
 * 实现 MCP 协议的核心组件：
 * - Stdio Transport: 启动本地 MCP Server 进程，通过 stdin/stdout 通信
 * - SSE Transport: 通过 HTTP SSE 连接远程 MCP Server
 * - JSON-RPC 2.0 消息协议
 * - 工具发现 (tools/list) + 工具调用 (tools/call) 的核心能力
 *
 * 协议规范: https://spec.modelcontextprotocol.io/
 * Anthropic 于 2024年11月发布，正在成为 AI 工具交互的行业标准。
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "myagent.tool.mcp", name = "enabled", havingValue = "true")
public class McpClientTool implements ToolExecutor {

    private final McpConfig config;
    private final ObjectMapper objectMapper;
    private final Map<String, McpServerConnection> connections = new ConcurrentHashMap<>();

    private static final String NAME = "mcp_client";
    private static final String MCP_VERSION = "2024-11-05";
    private static final int CONNECT_TIMEOUT_SECONDS = 10;

    public McpClientTool(McpConfig config) {
        this.config = config;
        this.objectMapper = new ObjectMapper();
    }

    @Override
    public ToolResult execute(Map<String, Object> parameters) {
        long start = System.currentTimeMillis();
        String action = (String) parameters.getOrDefault("action", "list_tools");
        String serverName = (String) parameters.getOrDefault("server_name", "");

        if (serverName.isBlank() && !"list_servers".equals(action)) {
            return ToolResult.fail("参数 server_name 不能为空", System.currentTimeMillis() - start);
        }

        try {
            return switch (action) {
                case "list_servers" -> listServers(start);
                case "list_tools" -> listTools(serverName, start);
                case "call_tool" -> callServerTool(serverName, parameters, start);
                default -> ToolResult.fail("不支持的操作: " + action + " (支持: list_servers, list_tools, call_tool)",
                        System.currentTimeMillis() - start);
            };
        } catch (Exception e) {
            log.error("MCP operation failed: action={}, server={}", action, serverName, e);
            return ToolResult.fail("MCP 操作失败: " + e.getMessage(),
                    System.currentTimeMillis() - start);
        }
    }

    private ToolResult listServers(long start) {
        StringBuilder sb = new StringBuilder("## 已配置的 MCP Servers\n\n");
        for (McpServerConfig server : config.getServers()) {
            McpServerConnection conn = connections.get(server.getName());
            String status = conn != null && conn.isConnected() ? "✅ 已连接" : "⏸ 未连接";
            sb.append("- **").append(server.getName()).append("**: ")
                    .append(server.getTransport()).append(", ")
                    .append(status).append("\n");
        }
        if (config.getServers().isEmpty()) {
            sb.append("暂无配置的 MCP Server。");
        }
        return ToolResult.ok(sb.toString(), System.currentTimeMillis() - start);
    }

    /**
     * 列出 MCP Server 的所有可用工具 — 对标 Claude Desktop 的 MCP 工具发现
     */
    private ToolResult listTools(String serverName, long start) {
        McpServerConnection conn = getOrConnect(serverName);
        if (conn == null) {
            return ToolResult.fail("MCP Server 未配置或连接失败: " + serverName,
                    System.currentTimeMillis() - start);
        }

        try {
            JsonNode response = sendJsonRpc(conn, "tools/list", null);

            StringBuilder sb = new StringBuilder();
            sb.append("## MCP Server: ").append(serverName).append("\n\n");

            if (response.has("result") && response.get("result").has("tools")) {
                JsonNode tools = response.get("result").get("tools");
                sb.append("共发现 ").append(tools.size()).append(" 个工具:\n\n");
                for (JsonNode tool : tools) {
                    sb.append("- **").append(tool.path("name").asText("?")).append("**");
                    String desc = tool.path("description").asText("");
                    if (!desc.isEmpty()) sb.append(": ").append(desc);
                    sb.append("\n");
                }
                return ToolResult.ok(sb.toString(), System.currentTimeMillis() - start);
            }

            return ToolResult.ok(sb.append("(未发现工具)").toString(),
                    System.currentTimeMillis() - start);

        } catch (Exception e) {
            return ToolResult.fail("列出工具失败: " + e.getMessage(),
                    System.currentTimeMillis() - start);
        }
    }

    /**
     * 调用 MCP Server 上的具体工具 — 对标 Claude 调用 MCP 工具
     */
    private ToolResult callServerTool(String serverName, Map<String, Object> params, long start) {
        String toolName = (String) params.getOrDefault("tool_name", "");
        if (toolName.isBlank()) {
            return ToolResult.fail("参数 tool_name 不能为空", System.currentTimeMillis() - start);
        }

        McpServerConnection conn = getOrConnect(serverName);
        if (conn == null) {
            return ToolResult.fail("MCP Server 未连接: " + serverName,
                    System.currentTimeMillis() - start);
        }

        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> toolArgs = (Map<String, Object>) params.getOrDefault("arguments", Map.of());

            ObjectNode requestParams = objectMapper.createObjectNode();
            requestParams.put("name", toolName);
            requestParams.set("arguments", objectMapper.valueToTree(toolArgs));

            JsonNode response = sendJsonRpc(conn, "tools/call", requestParams);

            if (response.has("error")) {
                return ToolResult.fail("MCP 工具调用错误: " + response.get("error").path("message").asText("Unknown"),
                        System.currentTimeMillis() - start);
            }

            String result = response.path("result").path("content").toString();
            return ToolResult.ok("## MCP 工具调用结果\n" +
                    "Server: " + serverName + "\n" +
                    "Tool: " + toolName + "\n\n" +
                    "```json\n" + result + "\n```",
                    System.currentTimeMillis() - start);

        } catch (Exception e) {
            return ToolResult.fail("MCP 工具调用失败: " + e.getMessage(),
                    System.currentTimeMillis() - start);
        }
    }

    /**
     * 获取或建立与 MCP Server 的连接
     */
    private McpServerConnection getOrConnect(String serverName) {
        return connections.computeIfAbsent(serverName, name -> {
            McpServerConfig serverConfig = config.getServers().stream()
                    .filter(s -> s.getName().equals(name))
                    .findFirst()
                    .orElse(null);
            if (serverConfig == null) {
                log.warn("MCP server not configured: {}", name);
                return null;
            }

            try {
                McpServerConnection conn;
                if ("sse".equals(serverConfig.getTransport())) {
                    conn = new SseConnection(serverConfig);
                } else {
                    conn = new StdioConnection(serverConfig);
                }
                conn.connect();
                log.info("MCP connected to server: {} (transport={})", name, serverConfig.getTransport());
                return conn;
            } catch (Exception e) {
                log.error("Failed to connect to MCP server: {}", name, e);
                return null;
            }
        });
    }

    /**
     * 发送 JSON-RPC 2.0 请求到 MCP Server
     */
    private JsonNode sendJsonRpc(McpServerConnection conn, String method, ObjectNode params) throws Exception {
        ObjectNode request = objectMapper.createObjectNode();
        request.put("jsonrpc", "2.0");
        request.put("id", conn.nextRequestId());
        request.put("method", method);
        if (params != null) {
            request.set("params", params);
        }

        String responseJson = conn.send(objectMapper.writeValueAsString(request));
        return objectMapper.readTree(responseJson);
    }

    // ─── MCP Transport Implementations ──────────────────────────────────────

    /**
     * MCP Server 连接抽象
     */
    private interface McpServerConnection {
        void connect() throws Exception;
        String send(String jsonRpcRequest) throws Exception;
        boolean isConnected();
        int nextRequestId();
        void close();
    }

    /**
     * Stdio Transport — 通过启动子进程通信
     */
    private class StdioConnection implements McpServerConnection {
        private final McpServerConfig config;
        private Process process;
        private BufferedWriter writer;
        private BufferedReader reader;
        private final AtomicInteger requestIdCounter = new AtomicInteger(1);
        private volatile boolean connected = false;

        StdioConnection(McpServerConfig config) { this.config = config; }

        @Override
        public void connect() throws Exception {
            List<String> cmd = new ArrayList<>();
            cmd.add(config.getCommand());
            cmd.addAll(config.getArgs());

            ProcessBuilder pb = new ProcessBuilder(cmd);
            config.getEnv().forEach(pb.environment()::put);
            pb.redirectErrorStream(false);

            process = pb.start();
            writer = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
            reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));

            // 发送初始化请求
            ObjectNode initParams = objectMapper.createObjectNode();
            initParams.put("protocolVersion", MCP_VERSION);
            ObjectNode capabilities = objectMapper.createObjectNode();
            initParams.set("capabilities", capabilities);
            initParams.putObject("clientInfo").put("name", "MyAgent-SpringAI").put("version", "1.0.0");

            ObjectNode initReq = objectMapper.createObjectNode();
            initReq.put("jsonrpc", "2.0");
            initReq.put("id", requestIdCounter.getAndIncrement());
            initReq.put("method", "initialize");
            initReq.set("params", initParams);

            String resp = send(objectMapper.writeValueAsString(initReq));
            log.debug("MCP stdio init response: {}", resp);
            connected = true;
        }

        @Override
        public String send(String jsonRpcRequest) throws Exception {
            if (!connected || process == null || !process.isAlive()) {
                throw new IOException("MCP stdio connection not alive");
            }
            writer.write(jsonRpcRequest);
            writer.newLine();
            writer.flush();

            // 读取响应 (简便实现：读一行 JSON)
            String line = reader.readLine();
            if (line == null) throw new IOException("MCP stdio response is null (process may have died)");
            return line;
        }

        @Override public boolean isConnected() { return connected && process != null && process.isAlive(); }
        @Override public int nextRequestId() { return requestIdCounter.getAndIncrement(); }

        @Override
        public void close() {
            connected = false;
            try { writer.close(); } catch (Exception ignored) {}
            try { reader.close(); } catch (Exception ignored) {}
            if (process != null) process.destroyForcibly();
        }
    }

    /**
     * SSE Transport — 通过 HTTP 连接远程 MCP Server
     */
    private class SseConnection implements McpServerConnection {
        private final McpServerConfig config;
        private final HttpClient httpClient;
        private final AtomicInteger requestIdCounter = new AtomicInteger(1);
        private volatile boolean connected = false;

        SseConnection(McpServerConfig config) {
            this.config = config;
            this.httpClient = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(CONNECT_TIMEOUT_SECONDS))
                    .build();
        }

        @Override
        public void connect() throws Exception {
            // MCP SSE 协议的简化实现：POST JSON-RPC 到 /message 端点
            // 完整实现需要处理 SSE 事件流，这里提供核心 JSON-RPC over HTTP 能力
            connected = true;
            log.info("MCP SSE connection established to {}", config.getUrl());
        }

        @Override
        public String send(String jsonRpcRequest) throws Exception {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(config.getUrl() + "/message"))
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofMillis(config.isAutoReconnect() ? 30000 : 10000))
                    .POST(HttpRequest.BodyPublishers.ofString(jsonRpcRequest))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new IOException("MCP SSE HTTP error: " + response.statusCode() + " " + response.body());
            }
            return response.body();
        }

        @Override public boolean isConnected() { return connected; }
        @Override public int nextRequestId() { return requestIdCounter.getAndIncrement(); }
        @Override public void close() { connected = false; }
    }

    @Override
    public ValidationResult validate(Map<String, Object> parameters) {
        String action = (String) parameters.getOrDefault("action", "list_servers");
        if (!List.of("list_servers", "list_tools", "call_tool").contains(action)) {
            return ValidationResult.fail("不支持的操作: " + action);
        }
        if (!"list_servers".equals(action) && ((String) parameters.getOrDefault("server_name", "")).isBlank()) {
            return ValidationResult.fail("参数 server_name 不能为空");
        }
        if ("call_tool".equals(action) && ((String) parameters.getOrDefault("tool_name", "")).isBlank()) {
            return ValidationResult.fail("调用工具时 tool_name 不能为空");
        }
        return ValidationResult.ok();
    }

    @Override
    public ToolDefinition getDefinition() {
        return ToolDefinition.builder()
                .name(NAME)
                .description("""
                        MCP 协议客户端：通过 Model Context Protocol 发现和调用第三方工具。
                        MCP 是 Anthropic 发布的开放标准，用于 LLM 与外部工具的标准化交互。

                        操作类型：
                        - list_servers: 列出配置的 MCP Server
                        - list_tools: 列出指定 Server 的可用工具
                        - call_tool: 调用指定工具

                        适用场景：
                        - 接入第三方 MCP Server 的工具能力
                        - 扩展 Agent 工具生态
                        - 连接外部数据源和服务""")
                .parametersSchema(Map.of(
                        "type", "object",
                        "properties", Map.of(
                                "action", Map.of("type", "string", "description", "操作类型", "enum", List.of("list_servers", "list_tools", "call_tool")),
                                "server_name", Map.of("type", "string", "description", "MCP Server 名称"),
                                "tool_name", Map.of("type", "string", "description", "要调用的工具名称 (action=call_tool 时必需)"),
                                "arguments", Map.of("type", "object", "description", "工具调用参数 (action=call_tool 时使用)")
                        ),
                        "required", List.of("action")
                ))
                .category("mcp")
                .requireAuth(true)
                .requiresApproval(true)
                .enabled(true)
                .timeout(config.getTimeout())
                .build();
    }

    @Override
    public String getName() {
        return NAME;
    }
}
