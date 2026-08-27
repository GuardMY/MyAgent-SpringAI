package com.myagent.plugin.tool.impl;

import com.myagent.plugin.tool.ToolDefinition;
import com.myagent.plugin.tool.ToolExecutor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.*;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.net.InetAddress;
import java.net.URI;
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

    /** 禁止访问的主机名前缀/域名（含云元数据服务主机名） */
    private static final List<String> BLOCKED_HOST_NAMES = List.of(
            "localhost", "metadata.google.internal", "instance-data");

    /** 禁止访问的 IP 前缀（内网/链路本地/云元数据/CGNAT/回环，含 IPv6） */
    private static final List<String> BLOCKED_IP_PREFIXES = List.of(
            "127.", "10.", "172.16.", "172.17.", "172.18.", "172.19.",
            "172.20.", "172.21.", "172.22.", "172.23.", "172.24.", "172.25.",
            "172.26.", "172.27.", "172.28.", "172.29.", "172.30.", "172.31.",
            "192.168.", "0.", "169.254.", "100.64.", "100.100.100.", "::1",
            "0:0:0:0:0:0:0:1", "::ffff:", "0:0:0:0:0:0:ffff:", "fe80:",
            "fc00:", "fd00:");

    public HttpRequestTool() {
        // 显式超时 + 禁用重定向（SSRF 防护：黑名单只校验初始 URL，跟随 302 可绕过）
        java.net.http.HttpClient httpClient = java.net.http.HttpClient.newBuilder()
                .connectTimeout(java.time.Duration.ofSeconds(10))
                .followRedirects(java.net.http.HttpClient.Redirect.NEVER)
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(java.time.Duration.ofSeconds(10));
        this.restTemplate = new RestTemplate(factory);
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

        // 安全检查：解析 host 并校验 IP，阻止内网/云元数据访问
        // （host 解析 + IP 前缀校验，杜绝十进制/八进制/十六进制 IP 与 DNS 双解析绕过；
        //   子串匹配不再误伤路径/参数中含 "metadata"、"10." 等片段的合法 URL）
        String blockedReason = checkBlockedUrl(url);
        if (blockedReason != null) {
            log.warn("Blocked internal network request: {} ({})", url, blockedReason);
            return ToolResult.fail("安全限制：不允许访问内网地址",
                    System.currentTimeMillis() - start);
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

    /**
     * 校验目标 URL 是否允许访问（SSRF 防护）。
     * host 名黑名单 + DNS 解析后逐 IP 前缀校验；解析失败/非法 URL 一律拒绝（安全优先）。
     *
     * @return 被拦截原因（null 表示允许）
     */
    private String checkBlockedUrl(String url) {
        try {
            URI uri = new URI(url);
            String host = uri.getHost();
            if (host == null || host.isBlank()) {
                return "no host";
            }
            String lowerHost = host.toLowerCase(java.util.Locale.ROOT);

            // 1. 主机名黑名单（精确/子域匹配）
            for (String blocked : BLOCKED_HOST_NAMES) {
                if (lowerHost.equals(blocked) || lowerHost.endsWith("." + blocked)) {
                    return "blocked hostname: " + lowerHost;
                }
            }

            // 2. DNS 解析出全部 IP（含 A/AAAA 双栈），逐 IP 前缀校验
            //    十进制/十六进制/八进制 IP 字面量会被 InetAddress 正常解析并命中前缀；
            //    IPv4-mapped IPv6（::ffff:x.x.x.x）也归一化命中（::ffff: 前缀）
            //    注：校验与连接是两次独立 DNS 解析，存在理论上的 DNS rebinding
            //    TOCTOU 窗口；生产环境建议在网关层再做出口 IP 限制
            InetAddress[] addresses = InetAddress.getAllByName(host);
            for (InetAddress addr : addresses) {
                String ip = addr.getHostAddress();
                // IPv6 去掉 zone index（如 fe80::1%eth0）
                int zoneIdx = ip.indexOf('%');
                if (zoneIdx > 0) {
                    ip = ip.substring(0, zoneIdx);
                }
                for (String blocked : BLOCKED_IP_PREFIXES) {
                    if (ip.startsWith(blocked)) {
                        return "blocked ip: " + ip;
                    }
                }
            }
            return null;
        } catch (Exception e) {
            // URL 非法或 DNS 解析失败：拒绝（安全优先，宁可不可用不可被利用）
            return "invalid url or dns resolution failed: " + e.getMessage();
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
                .requiresApproval(true)
                .enabled(false)
                .timeout(30000)
                .build();
    }

    @Override
    public String getName() {
        return NAME;
    }
}
