package com.myagent.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * Web搜索工具配置 — 对标 ChatGPT Browsing / Perplexity 搜索能力
 *
 * 支持多搜索后端:
 * - brave: Brave Search API (免费额度, Claude 同款)
 * - serpapi: SerpAPI (Google 搜索结果)
 * - bing: Bing Web Search API
 * - bocha: 博查 Web Search API
 * - zhipu: 智谱 Web Search API
 */
@Data
@Configuration
@ConfigurationProperties(prefix = "myagent.tool.web-search")
public class WebSearchConfig {

    /** 搜索后端: brave | serpapi | bing | bocha | zhipu */
    private String provider = "brave";

    /** API Key */
    private String apiKey = "";

    /** API Base URL (可自定义代理) */
    private String baseUrl = "https://api.search.brave.com/res/v1/web/search";

    /** 返回结果数量上限 */
    private int maxResults = 10;

    /** 请求超时(ms) */
    private int timeout = 15000;

    /** 是否启用安全搜索 */
    private boolean safeSearch = true;

    /** 搜索结果语言/地区 */
    private String country = "CN";
    private String language = "zh-CN";
}
