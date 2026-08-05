package com.myagent.plugin.tool.impl;

import com.myagent.config.WebSearchConfig;
import com.myagent.plugin.tool.ToolExecutor;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class WebSearchToolTest {

    @Test
    void distinguishesCompletedSearchFromDirectEvidence() {
        WebSearchConfig config = new WebSearchConfig();
        config.setProvider("cnbing");
        RestTemplate restTemplate = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.bindTo(restTemplate).build();
        server.expect(request -> assertThat(request.getURI().toString())
                        .startsWith("https://cn.bing.com/search"))
                .andRespond(withSuccess("""
                        <li class="b_algo">
                          <h2><a href="https://example.test/schedule">2026年世界杯赛程</a></h2>
                          <p>赛事将在美国、加拿大和墨西哥举行。</p>
                        </li>
                        """, new MediaType("text", "html", StandardCharsets.UTF_8)));

        WebSearchTool tool = new WebSearchTool(config, restTemplate);
        ToolExecutor.ToolResult result = tool.execute(Map.of("query", "2026世界杯决赛结果"));

        assertThat(result.success()).isTrue();
        assertThat(result.metadata())
                .containsEntry("resultCount", 1)
                .containsEntry("relevantCount", 0)
                .containsEntry("evidenceFound", false);
        assertThat(result.content()).contains("未找到可直接支持结论的来源");
        server.verify();
    }

    @Test
    void marksAResultContainingTheFullQueryAsEvidence() {
        WebSearchConfig config = new WebSearchConfig();
        config.setProvider("cnbing");
        RestTemplate restTemplate = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.bindTo(restTemplate).build();
        server.expect(request -> assertThat(request.getURI().toString())
                        .startsWith("https://cn.bing.com/search"))
                .andRespond(withSuccess("""
                        <li class="b_algo">
                          <h2><a href="https://example.test/final">2026世界杯决赛结果：甲队夺冠，比分 3-2</a></h2>
                          <p>2026世界杯决赛结果已由赛事组织方公布。</p>
                        </li>
                        """, new MediaType("text", "html", StandardCharsets.UTF_8)));

        WebSearchTool tool = new WebSearchTool(config, restTemplate);
        ToolExecutor.ToolResult result = tool.execute(Map.of("query", "2026世界杯决赛结果"));

        assertThat(result.success()).isTrue();
        assertThat(result.content()).contains("**1. 2026世界杯决赛结果：甲队夺冠，比分 3-2**");
        assertThat(result.metadata())
                .containsEntry("resultCount", 1)
                .containsEntry("relevantCount", 1)
                .containsEntry("evidenceFound", true);
        assertThat(result.content()).contains("已找到可能直接支持结论的候选来源");
        server.verify();
    }

    @Test
    void doesNotTreatAResultPredictionAsDirectEvidence() {
        WebSearchConfig config = new WebSearchConfig();
        config.setProvider("cnbing");
        RestTemplate restTemplate = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.bindTo(restTemplate).build();
        server.expect(request -> assertThat(request.getURI().toString())
                        .startsWith("https://cn.bing.com/search"))
                .andRespond(withSuccess("""
                        <li class="b_algo">
                          <h2><a href="https://example.test/prediction">2026世界杯决赛结果预测：谁会夺冠？</a></h2>
                          <p>赛前前瞻与赔率分析，预测冠军热门球队。</p>
                        </li>
                        """, new MediaType("text", "html", StandardCharsets.UTF_8)));

        WebSearchTool tool = new WebSearchTool(config, restTemplate);
        ToolExecutor.ToolResult result = tool.execute(Map.of("query", "2026世界杯决赛结果"));

        assertThat(result.success()).isTrue();
        assertThat(result.metadata())
                .containsEntry("resultCount", 1)
                .containsEntry("relevantCount", 1)
                .containsEntry("evidenceFound", false);
        assertThat(result.content()).contains("未找到可直接支持结论的来源");
        server.verify();
    }

    @Test
    void searchesBochaWithItsOfficialRequestContractAndParsesDataWebPages() {
        WebSearchConfig config = new WebSearchConfig();
        config.setProvider("bocha");
        config.setApiKey("bocha-test-key");
        RestTemplate restTemplate = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.bindTo(restTemplate).build();
        server.expect(requestTo("https://api.bochaai.com/v1/web-search"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer bocha-test-key"))
                .andExpect(header(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(content().json("""
                        {
                          "query": "OpenAI 官方网站",
                          "freshness": "noLimit",
                          "summary": true,
                          "count": 10
                        }
                        """, true))
                .andRespond(withSuccess("""
                        {
                          "code": 200,
                          "data": {
                            "webPages": {
                              "value": [
                                {
                                  "name": "OpenAI 官方网站",
                                  "url": "https://openai.com/",
                                  "snippet": "普通网页摘要",
                                  "summary": "OpenAI 官方网站提供模型、产品与研究信息。"
                                }
                              ]
                            }
                          }
                        }
                        """, MediaType.APPLICATION_JSON));

        WebSearchTool tool = new WebSearchTool(config, restTemplate);
        ToolExecutor.ToolResult result = tool.execute(Map.of("query", "OpenAI 官方网站"));

        assertThat(result.success()).isTrue();
        assertThat(result.content())
                .contains("**1. OpenAI 官方网站**")
                .contains("https://openai.com/")
                .contains("OpenAI 官方网站提供模型、产品与研究信息。")
                .doesNotContain("普通网页摘要");
        assertThat(result.metadata())
                .containsEntry("provider", "bocha")
                .containsEntry("resultCount", 1)
                .containsEntry("evidenceFound", true);
        server.verify();
    }

    @Test
    void searchesZhipuWithItsOfficialRequestContractAndParsesSearchResult() {
        WebSearchConfig config = new WebSearchConfig();
        config.setProvider("zhipu");
        config.setApiKey("zhipu-test-key");
        RestTemplate restTemplate = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.bindTo(restTemplate).build();
        server.expect(requestTo("https://open.bigmodel.cn/api/paas/v4/web_search"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer zhipu-test-key"))
                .andExpect(header(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(content().json("""
                        {
                          "search_query": "OpenAI 官方网站",
                          "search_engine": "search_std",
                          "search_intent": false,
                          "count": 10,
                          "content_size": "medium"
                        }
                        """, true))
                .andRespond(withSuccess("""
                        {
                          "id": "web-search-request",
                          "search_result": [
                            {
                              "title": "OpenAI 官方网站",
                              "link": "https://openai.com/",
                              "content": "OpenAI 官方网站提供最新模型、产品与研究信息。",
                              "media": "OpenAI"
                            }
                          ]
                        }
                        """, MediaType.APPLICATION_JSON));

        WebSearchTool tool = new WebSearchTool(config, restTemplate);
        ToolExecutor.ToolResult result = tool.execute(Map.of("query", "OpenAI 官方网站"));

        assertThat(result.success()).isTrue();
        assertThat(result.content())
                .contains("**1. OpenAI 官方网站**")
                .contains("https://openai.com/")
                .contains("OpenAI 官方网站提供最新模型、产品与研究信息。");
        assertThat(result.metadata())
                .containsEntry("provider", "zhipu")
                .containsEntry("resultCount", 1)
                .containsEntry("evidenceFound", true);
        server.verify();
    }

    @Test
    void usesConfiguredBaseUrlForApiProvider() {
        WebSearchConfig config = new WebSearchConfig();
        config.setProvider("bocha");
        config.setApiKey("bocha-test-key");
        config.setBaseUrl("https://search-gateway.example/bocha");
        RestTemplate restTemplate = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.bindTo(restTemplate).build();
        server.expect(requestTo("https://search-gateway.example/bocha"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer bocha-test-key"))
                .andRespond(withSuccess("""
                        {"webPages":{"value":[]}}
                        """, MediaType.APPLICATION_JSON));

        WebSearchTool tool = new WebSearchTool(config, restTemplate);
        ToolExecutor.ToolResult result = tool.execute(Map.of("query", "代理搜索"));

        assertThat(result.success()).isTrue();
        assertThat(result.metadata()).containsEntry("provider", "bocha");
        server.verify();
    }
}
