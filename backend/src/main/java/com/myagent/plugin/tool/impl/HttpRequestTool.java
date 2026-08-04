package com.myagent.plugin.tool.impl;

import com.myagent.plugin.tool.ToolDefinition;
import com.myagent.plugin.tool.ToolExecutor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.*;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.util.List;
import java.util.Map;

/**
 * 通用 HTTP 请求工具 — 对标 ChatGPT GPTs Actions / Coze 自定义插件
 *
 * Agent 通过此工具可以调用任意第三方 REST API，是工具生态的放大器。
 * 支持 GET/POST/PUT/DELETE/PATCH 方法，自定义 Headers 和 Body。
 *
 * 安全限制：
 * - 禁止访问内网地址 (localhost/10.x/172.16-31.x/192.168.x)
 * - 默认超时限制
 * - 响应体大小截断
 */
@Slf4j
@Component
public class HttpRequestTool implements ToolExecutor {

    private final RestTemplate restTemplate;

    private static final String NAME = "http_request";
    private static final int MAX_RESPONSE_SIZE = 50_000; // 50KB

    /** 禁止访问的 IP 段（含云元数据服务 169.254.169.254 与 CGNAT/链路本地） */
    private static final List<String> BLOCKED_HOSTS = List.of(
            "localhost", "127.", "10.", "172.16.", "172.17.", "172.18.",
            "172.19.", "172.20.", "172.21.", "172.22.", "172.23.",
            "172.24.", "172.25.", "172.26.", "172.27.", "172.28.",
            "172.29.", "172.30.", "172.31.", "192.168.", "0.0.0.0",
            "169.254.", "100.64.", "metadata.google.internal",
            "metadata", "instance-data"
    );

    public HttpRequestTool() {
        this.restTemplate = new RestTemplate();
        // 显式超时：避免外部 URL 无响应时挂起工具编排
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(10_000);
        factory.setReadTimeout(10_000);
        this.restTemplate.setRequestFactory(factory);
    }

    @Override
    public ToolResult execute(Map<String, Object> parameters) {
        long start = System.currentTimeMillis();
        String url = (String) parameters.getOrDefault("url", "");
        String method = ((String) parameters.getOrDefault("method", "GET")).toUpperCase();
        @SuppressWarnings("unchecked")
        Map<String, String> headers = (Map<String, String>) parameters.getOrDefault("headers", Map.of());
        String body = (String) parameters.getOrDefault("body", "");

        if (url == null || url.isBlank()) {
            return ToolResult.fail("URL 不能为空", System.currentTimeMillis() - start);
        }

        // 安全检查：阻止内网访问
        String lowerUrl = url.toLowerCase();
        for (String blocked : BLOCKED_HOSTS) {
            if (lowerUrl.contains(blocked)) {
                log.warn("Blocked internal network request: {}", url);
                return ToolResult.fail("安全限制：不允许访问内网地址",
                        System.currentTimeMillis() - start);
            }
        }

        try {
            // 构建请求
            HttpHeaders httpHeaders = new HttpHeaders();
            headers.forEach(httpHeaders::set);

            HttpEntity<String> entity;
            if (!body.isBlank() && (method.equals("POST") || method.equals("PUT") || method.equals("PATCH"))) {
                httpHeaders.setContentType(MediaType.APPLICATION_JSON);
                entity = new HttpEntity<>(body, httpHeaders);
            } else {
                entity = new HttpEntity<>(httpHeaders);
            }

            ResponseEntity<String> response = restTemplate.exchange(url,
                    HttpMethod.valueOf(method), entity, String.class);

            String responseBody = response.getBody() != null ? response.getBody() : "";
            if (responseBody.length() > MAX_RESPONSE_SIZE) {
                responseBody = responseBody.substring(0, MAX_RESPONSE_SIZE)
                        + "\n\n[响应已截断，原大小: " + response.getBody().length() + " bytes]";
            }

            StringBuilder result = new StringBuilder();
            result.append("HTTP ").append(response.getStatusCode().value()).append("\n");
            result.append("Content-Type: ").append(response.getHeaders().getContentType()).append("\n\n");
            result.append(responseBody);

            long duration = System.currentTimeMillis() - start;
            log.info("HTTP request completed: {} {}, status={}, duration={}ms",
                    method, url, response.getStatusCode().value(), duration);
            return ToolResult.ok(result.toString(), duration);

        } catch (Exception e) {
            log.error("HTTP request failed: {} {}", method, url, e);
            return ToolResult.fail("HTTP 请求失败: " + e.getMessage(),
                    System.currentTimeMillis() - start);
        }
    }

    @Override
    public ValidationResult validate(Map<String, Object> parameters) {
        String url = (String) parameters.getOrDefault("url", "");
        if (url.isBlank()) {
            return ValidationResult.fail("参数 url 不能为空");
        }
        if (!url.toLowerCase().startsWith("http://") && !url.toLowerCase().startsWith("https://")) {
            return ValidationResult.fail("URL 必须以 http:// 或 https:// 开头");
        }
        String method = ((String) parameters.getOrDefault("method", "GET")).toUpperCase();
        if (!List.of("GET", "POST", "PUT", "DELETE", "PATCH").contains(method)) {
            return ValidationResult.fail("不支持的 HTTP 方法: " + method + " (支持 GET/POST/PUT/DELETE/PATCH)");
        }
        return ValidationResult.ok();
    }

    @Override
    public ToolDefinition getDefinition() {
        return ToolDefinition.builder()
                .name(NAME)
                .description("""
                        通用 HTTP 请求工具：调用任意第三方 REST API。
                        适用于：
                        - 查询外部数据源（天气、汇率、股票等）
                        - 调用第三方服务接口
                        - 触发外部系统流程
                        注意：出于安全考虑，不允许访问内网地址。""")
                .parametersSchema(Map.of(
                        "type", "object",
                        "properties", Map.of(
                                "url", Map.of("type", "string", "description", "请求的完整 URL"),
                                "method", Map.of("type", "string", "description", "HTTP 方法", "enum", List.of("GET", "POST", "PUT", "DELETE", "PATCH")),
                                "headers", Map.of("type", "object", "description", "自定义 HTTP Headers"),
                                "body", Map.of("type", "string", "description", "请求体 (JSON 字符串, POST/PUT/PATCH 时使用)")
                        ),
                        "required", List.of("url")
                ))
                .category("api")
                .requireAuth(true)
                .enabled(true)
                .timeout(30000)
                .build();
    }

    @Override
    public String getName() {
        return NAME;
    }
}
