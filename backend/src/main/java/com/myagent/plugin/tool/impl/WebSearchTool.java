package com.myagent.plugin.tool.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.myagent.config.WebSearchConfig;
import com.myagent.plugin.tool.ToolDefinition;
import com.myagent.plugin.tool.ToolExecutor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.*;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Web搜索工具 — 对标 ChatGPT Browsing / Claude Web Search / Perplexity
 *
 * 支持多搜索后端 (Brave / SerpAPI / Bing)，自动降级。
 * 搜索结果经过格式化，适合直接注入 LLM 上下文。
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "myagent.tool.web-search", name = "enabled", havingValue = "true", matchIfMissing = true)
public class WebSearchTool implements ToolExecutor {

    private final WebSearchConfig config;
    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;

    private static final String NAME = "web_search";

    public WebSearchTool(WebSearchConfig config) {
        this.config = config;
        this.restTemplate = new RestTemplate();
        // 必须显式设置连接/读取超时：RestTemplate 默认无限等待，
        // 外部搜索 API 无响应时会导致整个工具编排挂起、前端长时间无反馈
        int timeoutMs = config.getTimeout() > 0 ? config.getTimeout() : 6000;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(timeoutMs);
        factory.setReadTimeout(timeoutMs);
        this.restTemplate.setRequestFactory(factory);
        this.objectMapper = new ObjectMapper();
    }

    @Override
    public ToolResult execute(Map<String, Object> parameters) {
        long start = System.currentTimeMillis();
        String query = (String) parameters.getOrDefault("query", "");
        int count = parameters.containsKey("count")
                ? ((Number) parameters.get("count")).intValue()
                : config.getMaxResults();

        if (query == null || query.isBlank()) {
            return ToolResult.fail("搜索关键词不能为空", System.currentTimeMillis() - start);
        }

        // 免 Key 自动降级：brave/serpapi/bing 均需 API Key，未配置时
        // 自动切换 cnbing（cn.bing.com 网页搜索，国内网络可达，无需 Key）
        String effectiveProvider = config.getProvider().toLowerCase();
        if ((config.getApiKey() == null || config.getApiKey().isBlank())
                && ("brave".equals(effectiveProvider) || "serpapi".equals(effectiveProvider) || "bing".equals(effectiveProvider))) {
            log.warn("WebSearch api-key 未配置，自动切换 cnbing provider（免 Key）");
            effectiveProvider = "cnbing";
        }

        try {
            List<SearchResult> results = switch (effectiveProvider) {
                case "brave" -> searchBrave(query, count);
                case "serpapi" -> searchSerpApi(query, count);
                case "bing" -> searchBing(query, count);
                case "cnbing" -> searchCnBing(query, count);
                default -> {
                    log.warn("Unknown search provider: {}, falling back to cnbing", effectiveProvider);
                    yield searchCnBing(query, count);
                }
            };

            String formatted = formatResults(query, results);
            long duration = System.currentTimeMillis() - start;
            log.info("WebSearch completed: query='{}', results={}, duration={}ms",
                    query, results.size(), duration);
            return ToolResult.ok(formatted, duration);

        } catch (Exception e) {
            log.error("WebSearch failed: query='{}'", query, e);
            // 提示 LLM 该服务不可用，避免反复重试同一工具造成长时间等待
            return ToolResult.fail("搜索服务不可用（连接超时/失败）: " + e.getMessage()
                    + "。请勿再次尝试调用 web_search 工具；如需实时信息可改用 http_request 工具，或直接告知用户无法获取。",
                    System.currentTimeMillis() - start);
        }
    }

    /**
     * Brave Search API — Claude 同款搜索后端
     */
    private List<SearchResult> searchBrave(String query, int count) {
        String url = config.getBaseUrl() + "?q=" + java.net.URLEncoder.encode(query, java.nio.charset.StandardCharsets.UTF_8)
                + "&count=" + Math.min(count, 20);

        HttpHeaders headers = new HttpHeaders();
        headers.set("Accept", "application/json");
        headers.set("Accept-Encoding", "gzip");
        headers.set("X-Subscription-Token", config.getApiKey());

        ResponseEntity<JsonNode> resp = restTemplate.exchange(
                url, HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class);

        List<SearchResult> results = new ArrayList<>();
        if (resp.getBody() != null && resp.getBody().has("web")) {
            JsonNode web = resp.getBody().get("web");
            if (web.has("results")) {
                for (JsonNode r : web.get("results")) {
                    results.add(new SearchResult(
                            r.path("title").asText(""),
                            r.path("url").asText(""),
                            r.path("description").asText("")
                    ));
                }
            }
        }
        return results;
    }

    /**
     * SerpAPI — 获取 Google 搜索结果
     */
    private List<SearchResult> searchSerpApi(String query, int count) {
        String url = String.format("%s/search?q=%s&api_key=%s&num=%d&gl=%s&hl=%s",
                config.getBaseUrl(),
                java.net.URLEncoder.encode(query, java.nio.charset.StandardCharsets.UTF_8),
                config.getApiKey(), Math.min(count, 20), config.getCountry(), config.getLanguage());

        ResponseEntity<JsonNode> resp = restTemplate.getForEntity(url, JsonNode.class);

        List<SearchResult> results = new ArrayList<>();
        if (resp.getBody() != null && resp.getBody().has("organic_results")) {
            for (JsonNode r : resp.getBody().get("organic_results")) {
                results.add(new SearchResult(
                        r.path("title").asText(""),
                        r.path("link").asText(""),
                        r.path("snippet").asText("")
                ));
            }
        }
        return results;
    }

    /**
     * Bing Web Search API
     */
    private List<SearchResult> searchBing(String query, int count) {
        String url = config.getBaseUrl() + "?q=" + java.net.URLEncoder.encode(query, java.nio.charset.StandardCharsets.UTF_8)
                + "&count=" + Math.min(count, 20) + "&mkt=" + config.getLanguage();

        HttpHeaders headers = new HttpHeaders();
        headers.set("Ocp-Apim-Subscription-Key", config.getApiKey());

        ResponseEntity<JsonNode> resp = restTemplate.exchange(
                url, HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class);

        List<SearchResult> results = new ArrayList<>();
        if (resp.getBody() != null && resp.getBody().has("webPages")) {
            JsonNode webPages = resp.getBody().get("webPages");
            if (webPages.has("value")) {
                for (JsonNode r : webPages.get("value")) {
                    results.add(new SearchResult(
                            r.path("name").asText(""),
                            r.path("url").asText(""),
                            r.path("snippet").asText("")
                    ));
                }
            }
        }
        return results;
    }

    /**
     * cn.bing.com 网页搜索 — 免 API Key，适用于国内网络环境
     * 解析 <li class="b_algo"> 结果块（标题/链接/摘要）
     */
    private List<SearchResult> searchCnBing(String query, int count) {
        String url = "https://cn.bing.com/search?q="
                + java.net.URLEncoder.encode(query, java.nio.charset.StandardCharsets.UTF_8)
                + "&mkt=zh-CN&setlang=zh-CN&count=" + Math.min(count, 20);

        HttpHeaders headers = new HttpHeaders();
        headers.set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36");
        headers.set("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8");
        headers.set("Accept", "text/html,application/xhtml+xml");

        ResponseEntity<String> resp = restTemplate.exchange(
                url, HttpMethod.GET, new HttpEntity<>(headers), String.class);
        String html = resp.getBody() == null ? "" : resp.getBody();
        // 防御：限制解析输入大小，避免超大响应页面的正则扫描耗时
        if (html.length() > 1_000_000) {
            html = html.substring(0, 1_000_000);
        }

        List<SearchResult> results = new ArrayList<>();
        Pattern itemPattern = Pattern.compile("<li class=\"b_algo\"[^>]*>(.*?)</li>", Pattern.DOTALL);
        Matcher itemMatcher = itemPattern.matcher(html);
        int max = Math.min(count, 20);
        while (itemMatcher.find() && results.size() < max) {
            String block = itemMatcher.group(1);
            String title = "";
            String link = "";
            Matcher linkMatcher = Pattern.compile(
                    "<h2[^>]*>\s*<a[^>]+href=\"([^\"]+)\"[^>]*>(.*?)</a>", Pattern.DOTALL).matcher(block);
            if (linkMatcher.find()) {
                link = linkMatcher.group(1);
                title = stripTags(linkMatcher.group(2));
            }
            String snippet = "";
            Matcher snippetMatcher = Pattern.compile("<p[^>]*>(.*?)</p>", Pattern.DOTALL).matcher(block);
            if (snippetMatcher.find()) {
                snippet = stripTags(snippetMatcher.group(1));
            }
            if (!title.isEmpty()) {
                results.add(new SearchResult(title, link, snippet));
            }
        }
        return results;
    }

    /** 去除 HTML 标签并反转义常见实体 */
    private String stripTags(String html) {
        if (html == null) return "";
        return html.replaceAll("<[^>]+>", "")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&nbsp;", " ")
                .trim();
    }

    /**
     * 格式化为 LLM 友好文本 — 对标 Perplexity 的结果呈现方式
     */
    private String formatResults(String query, List<SearchResult> results) {
        if (results.isEmpty()) {
            return "未找到与 \"" + query + "\" 相关的搜索结果。";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("## 搜索结果: \"").append(query).append("\"\n\n");
        for (int i = 0; i < results.size(); i++) {
            SearchResult r = results.get(i);
            sb.append("**").append(i + 1).append(". ").append(r.title()).append("**\n");
            sb.append("- URL: ").append(r.url()).append("\n");
            sb.append("- 摘要: ").append(r.snippet()).append("\n\n");
        }
        sb.append("---\n");
        sb.append("共找到 ").append(results.size()).append(" 条相关结果。");
        return sb.toString();
    }

    @Override
    public ValidationResult validate(Map<String, Object> parameters) {
        String query = (String) parameters.getOrDefault("query", "");
        if (query.isBlank()) {
            return ValidationResult.fail("参数 query (搜索关键词) 不能为空");
        }
        if (query.length() > 500) {
            return ValidationResult.fail("搜索关键词过长 (最多500字符)");
        }
        return ValidationResult.ok();
    }

    @Override
    public ToolDefinition getDefinition() {
        return ToolDefinition.builder()
                .name(NAME)
                .description("""
                        网络搜索工具：搜索互联网获取最新信息。适用于：
                        - 需要查找最新新闻、实时数据
                        - 用户询问你不知道的最新事件
                        - 需要验证或补充事实信息
                        返回格式化的搜索结果，包含标题、URL和摘要。""")
                .parametersSchema(Map.of(
                        "type", "object",
                        "properties", Map.of(
                                "query", Map.of("type", "string", "description", "搜索关键词，英文搜索用英文关键词效果更好"),
                                "count", Map.of("type", "integer", "description", "返回结果数量，默认10，最大20")
                        ),
                        "required", List.of("query")
                ))
                .category("api")
                .requireAuth(true)
                .enabled(true)
                .timeout(config.getTimeout())
                .build();
    }

    @Override
    public String getName() {
        return NAME;
    }

    /**
     * 搜索结果
     */
    private record SearchResult(String title, String url, String snippet) {}
}
