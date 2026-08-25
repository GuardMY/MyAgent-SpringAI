package com.myagent.plugin.tool.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.myagent.config.WebSearchConfig;
import com.myagent.plugin.tool.ToolDefinition;
import com.myagent.plugin.tool.ToolExecutor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.*;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.net.http.HttpClient;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Web搜索工具 — 对标 ChatGPT Browsing / Claude Web Search / Perplexity
 *
 * 支持多搜索后端 (Brave / SerpAPI / Bing / Bocha / Zhipu)，自动降级。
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
    private static final String BRAVE_BASE_URL = "https://api.search.brave.com/res/v1/web/search";
    private static final Map<String, String> DEFAULT_PROVIDER_BASE_URLS = Map.of(
            "brave", BRAVE_BASE_URL,
            "serpapi", "https://serpapi.com",
            "bing", "https://api.bing.microsoft.com/v7.0/search",
            "bocha", "https://api.bochaai.com/v1/web-search",
            "zhipu", "https://open.bigmodel.cn/api/paas/v4/web_search"
    );
    private static final List<String> NON_FINAL_OUTCOME_MARKERS = List.of(
            "预测", "前瞻", "赛程", "抽签", "预选赛", "资格赛", "门票", "赔率", "模拟",
            "prediction", "preview", "schedule", "fixture", "qualif", "draw", "ticket", "odds");
    private static final List<String> OUTCOME_SIGNALS = List.of(
            "夺冠", "战胜", "击败", "捧杯", "加冕", "赢得", "取胜", "获胜",
            "defeated", "beat", "won", "wins", "lifted", "crowned", "victory");
    private static final Pattern SCORE_PATTERN = Pattern.compile(
            "(?<!\\d)\\d{1,2}\\s*(?:[-:：]|比)\\s*\\d{1,2}(?!\\d)");

    @Autowired
    public WebSearchTool(WebSearchConfig config, HttpClient outboundHttpClient) {
        this(config, createRestTemplate(config, outboundHttpClient));
    }

    WebSearchTool(WebSearchConfig config, RestTemplate restTemplate) {
        this.config = config;
        this.restTemplate = restTemplate;
        this.objectMapper = new ObjectMapper();
    }

    private static RestTemplate createRestTemplate(WebSearchConfig config, HttpClient outboundHttpClient) {
        RestTemplate restTemplate = new RestTemplate();
        // 必须显式设置连接/读取超时：RestTemplate 默认无限等待，
        // 外部搜索 API 无响应时会导致整个工具编排挂起、前端长时间无反馈
        int timeoutMs = config.getTimeout() > 0 ? config.getTimeout() : 6000;
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(outboundHttpClient);
        factory.setReadTimeout(timeoutMs);
        restTemplate.setRequestFactory(factory);
        return restTemplate;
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

        // Preserve the legacy cnbing fallback for the existing overseas providers. New API-backed
        // providers fail explicitly without credentials so a selected domestic provider is not
        // silently replaced by an unreliable HTML scrape.
        String effectiveProvider = config.getProvider().toLowerCase(Locale.ROOT);
        boolean degradedProvider = false;
        if ((config.getApiKey() == null || config.getApiKey().isBlank())
                && canDegradeWithoutApiKey(effectiveProvider)) {
            log.warn("WebSearch api-key 未配置，自动切换 cnbing provider（免 Key）");
            effectiveProvider = "cnbing";
            degradedProvider = true;
        }
        if ((config.getApiKey() == null || config.getApiKey().isBlank())
                && requiresApiKey(effectiveProvider)) {
            return ToolResult.fail("搜索后端 " + effectiveProvider
                    + " 需要配置 WEB_SEARCH_API_KEY，未使用网页抓取降级以避免返回不可靠结果。",
                    System.currentTimeMillis() - start);
        }

        try {
            List<SearchResult> results = switch (effectiveProvider) {
                case "brave" -> searchBrave(query, count);
                case "serpapi" -> searchSerpApi(query, count);
                case "bing" -> searchBing(query, count);
                case "bocha" -> searchBocha(query, count);
                case "zhipu" -> searchZhipu(query, count);
                case "cnbing" -> searchCnBing(query, count);
                default -> {
                    log.warn("Unknown search provider: {}, falling back to cnbing", effectiveProvider);
                    yield searchCnBing(query, count);
                }
            };

            SearchAssessment assessment = assessResults(query, results);
            String formatted = formatResults(query, results, effectiveProvider, degradedProvider, assessment);
            long duration = System.currentTimeMillis() - start;
            log.info("WebSearch completed: query='{}', results={}, relevant={}, evidenceFound={}, duration={}ms",
                    query, results.size(), assessment.relevantCount(), assessment.evidenceFound(), duration);
            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("executionStatus", "completed");
            metadata.put("provider", effectiveProvider);
            metadata.put("degraded", degradedProvider);
            metadata.put("resultCount", results.size());
            metadata.put("relevantCount", assessment.relevantCount());
            metadata.put("evidenceFound", assessment.evidenceFound());
            return ToolResult.ok(formatted, duration, metadata);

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
        String url = resolveBaseUrl("brave") + "?q=" + java.net.URLEncoder.encode(query, java.nio.charset.StandardCharsets.UTF_8)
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
                resolveBaseUrl("serpapi"),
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
        String url = resolveBaseUrl("bing") + "?q=" + java.net.URLEncoder.encode(query, java.nio.charset.StandardCharsets.UTF_8)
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
     * 博查 Web Search API。
     * <p>
     * 响应的 {@code summary} 是面向大模型生成的长摘要，优先于普通 {@code snippet} 使用。
     */
    private List<SearchResult> searchBocha(String query, int count) throws Exception {
        Map<String, Object> requestBody = new LinkedHashMap<>();
        requestBody.put("query", query);
        requestBody.put("freshness", "noLimit");
        requestBody.put("summary", true);
        requestBody.put("count", boundedResultCount(count));

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setAccept(List.of(MediaType.APPLICATION_JSON));
        headers.setBearerAuth(config.getApiKey());

        HttpEntity<String> entity = new HttpEntity<>(objectMapper.writeValueAsString(requestBody), headers);
        ResponseEntity<JsonNode> resp = restTemplate.exchange(
                resolveBaseUrl("bocha"), HttpMethod.POST, entity, JsonNode.class);

        List<SearchResult> results = new ArrayList<>();
        JsonNode body = resp.getBody();
        if (body == null) {
            return results;
        }

        // 公开 API 当前直接返回 webPages；同时兼容网关将结果封装在 data 下的响应。
        JsonNode webPages = body.path("webPages");
        if (webPages.isMissingNode()) {
            webPages = body.path("data").path("webPages");
        }
        JsonNode values = webPages.path("value");
        if (!values.isArray()) {
            return results;
        }
        for (JsonNode result : values) {
            String snippet = result.path("summary").asText("");
            if (snippet.isBlank()) {
                snippet = result.path("snippet").asText("");
            }
            results.add(new SearchResult(
                    result.path("name").asText(""),
                    result.path("url").asText(""),
                    snippet
            ));
        }
        return results;
    }

    /**
     * 智谱 Web Search API。
     */
    private List<SearchResult> searchZhipu(String query, int count) throws Exception {
        Map<String, Object> requestBody = new LinkedHashMap<>();
        requestBody.put("search_query", query);
        requestBody.put("search_engine", "search_std");
        requestBody.put("search_intent", false);
        requestBody.put("count", boundedResultCount(count));
        requestBody.put("content_size", "medium");

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setAccept(List.of(MediaType.APPLICATION_JSON));
        headers.setBearerAuth(config.getApiKey());

        HttpEntity<String> entity = new HttpEntity<>(objectMapper.writeValueAsString(requestBody), headers);
        ResponseEntity<JsonNode> resp = restTemplate.exchange(
                resolveBaseUrl("zhipu"), HttpMethod.POST, entity, JsonNode.class);

        List<SearchResult> results = new ArrayList<>();
        JsonNode body = resp.getBody();
        if (body == null || !body.path("search_result").isArray()) {
            return results;
        }
        for (JsonNode result : body.path("search_result")) {
            results.add(new SearchResult(
                    result.path("title").asText(""),
                    result.path("link").asText(result.path("url").asText("")),
                    result.path("content").asText("")
            ));
        }
        return results;
    }

    private boolean requiresApiKey(String provider) {
        return DEFAULT_PROVIDER_BASE_URLS.containsKey(provider);
    }

    private boolean canDegradeWithoutApiKey(String provider) {
        return "brave".equals(provider) || "serpapi".equals(provider) || "bing".equals(provider);
    }

    /**
     * A single configured base URL cannot describe every provider. Preserve an explicitly
     * configured endpoint (for example, a proxy), but replace the historical Brave default with
     * the official endpoint for the selected provider.
     */
    private String resolveBaseUrl(String provider) {
        String configuredBaseUrl = config.getBaseUrl();
        if (configuredBaseUrl == null || configuredBaseUrl.isBlank()) {
            return DEFAULT_PROVIDER_BASE_URLS.getOrDefault(provider, BRAVE_BASE_URL);
        }

        String normalizedBaseUrl = trimTrailingSlash(configuredBaseUrl.trim());
        if (BRAVE_BASE_URL.equals(normalizedBaseUrl)) {
            return DEFAULT_PROVIDER_BASE_URLS.getOrDefault(provider, BRAVE_BASE_URL);
        }
        return normalizedBaseUrl;
    }

    private String trimTrailingSlash(String value) {
        return value.length() > 1 && value.endsWith("/")
                ? value.substring(0, value.length() - 1)
                : value;
    }

    private int boundedResultCount(int count) {
        return Math.max(1, Math.min(count, 20));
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
    private String formatResults(String query, List<SearchResult> results, String provider,
                                 boolean degradedProvider, SearchAssessment assessment) {
        StringBuilder sb = new StringBuilder();
        sb.append("## 搜索执行状态\n\n");
        sb.append("- 执行状态: 请求完成\n");
        sb.append("- 搜索后端: ").append(provider);
        if (degradedProvider) {
            sb.append("（未配置 API Key，使用降级网页抓取）");
        }
        sb.append("\n");
        sb.append("- 返回条目: ").append(results.size()).append("\n");
        sb.append("- 高相关条目: ").append(assessment.relevantCount()).append("\n");
        sb.append("- 证据评估: ").append(assessment.evidenceFound()
                ? "已找到可能直接支持结论的候选来源"
                : "未找到可直接支持结论的来源").append("\n\n");
        if (!assessment.evidenceFound()) {
            sb.append("注意: 本次请求本身已完成，但返回页面不足以验证用户问题的具体结论。"
                    + "不得仅依据模型旧知识或训练截止日期补充事实。\n\n");
        }
        if (results.isEmpty()) {
            sb.append("未找到与 \"").append(query).append("\" 相关的搜索结果。");
            return sb.toString();
        }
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

    /**
     * A successful HTTP response only proves that the search request completed. Estimate whether
     * the returned cards are relevant and, for outcome queries, contain an outcome signal rather
     * than a prediction, schedule, or other pre-event page.
     */
    private SearchAssessment assessResults(String query, List<SearchResult> results) {
        List<QueryTerm> terms = extractQueryTerms(query);
        if (terms.isEmpty() || results.isEmpty()) {
            return new SearchAssessment(0, false);
        }

        int relevantCount = 0;
        boolean evidenceFound = false;
        for (SearchResult result : results) {
            double score = relevanceScore(terms, result);
            if (score >= 0.55d) {
                relevantCount++;
            }
            if (score >= 0.70d && hasCandidateAnswerEvidence(query, result)) {
                evidenceFound = true;
            }
        }
        return new SearchAssessment(relevantCount, evidenceFound);
    }

    private boolean hasCandidateAnswerEvidence(String query, SearchResult result) {
        if (!isOutcomeQuery(query)) {
            return true;
        }

        String resultText = ((result.title() == null ? "" : result.title()) + " "
                + (result.snippet() == null ? "" : result.snippet())).toLowerCase(Locale.ROOT);
        if (NON_FINAL_OUTCOME_MARKERS.stream().anyMatch(resultText::contains)) {
            return false;
        }
        return SCORE_PATTERN.matcher(resultText).find()
                || OUTCOME_SIGNALS.stream().anyMatch(resultText::contains);
    }

    private boolean isOutcomeQuery(String query) {
        String normalized = query == null ? "" : query.toLowerCase(Locale.ROOT);
        return List.of("结果", "赛果", "比分", "冠军", "夺冠", "winner", "champion", "final result", "score")
                .stream()
                .anyMatch(normalized::contains);
    }

    private List<QueryTerm> extractQueryTerms(String query) {
        Map<String, Double> terms = new LinkedHashMap<>();
        String normalized = query == null ? "" : query.toLowerCase(Locale.ROOT);

        Matcher latinOrNumber = Pattern.compile("[a-z]{3,}|\\d{4,}").matcher(normalized);
        while (latinOrNumber.find()) {
            String term = latinOrNumber.group();
            // Years occur in many unrelated results, so do not let a date alone establish relevance.
            terms.put(term, term.matches("\\d{4,}") ? 0.25d : 1.0d);
        }

        Matcher han = Pattern.compile("[\\p{IsHan}]{2,}").matcher(normalized);
        while (han.find()) {
            String text = han.group();
            terms.putIfAbsent(text, 1.0d);
            for (int size = 2; size <= 3; size++) {
                for (int i = 0; i + size <= text.length(); i++) {
                    terms.putIfAbsent(text.substring(i, i + size), 1.0d);
                }
            }
        }

        return terms.entrySet().stream()
                .map(entry -> new QueryTerm(entry.getKey(), entry.getValue()))
                .toList();
    }

    private double relevanceScore(List<QueryTerm> terms, SearchResult result) {
        String title = (result.title() == null ? "" : result.title()).toLowerCase(Locale.ROOT);
        String snippet = (result.snippet() == null ? "" : result.snippet()).toLowerCase(Locale.ROOT);
        double totalWeight = terms.stream().mapToDouble(QueryTerm::weight).sum();
        if (totalWeight == 0) {
            return 0;
        }

        double matchedWeight = 0;
        for (QueryTerm term : terms) {
            if (title.contains(term.text()) || snippet.contains(term.text())) {
                matchedWeight += term.weight();
            }
        }
        return matchedWeight / totalWeight;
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

    private record QueryTerm(String text, double weight) {}

    private record SearchAssessment(int relevantCount, boolean evidenceFound) {}
}
