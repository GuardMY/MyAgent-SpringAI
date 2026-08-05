package com.myagent.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.myagent.core.llm.BaseLlmClient;
import com.myagent.core.llm.LlmParam;
import com.myagent.core.llm.LlmResponse;
import com.myagent.plugin.tool.ToolDefinition;
import com.myagent.plugin.tool.ToolExecutor;
import com.myagent.plugin.tool.ToolRegistry;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ToolCallingServiceTest {

    @Test
    void limitsToolExecutionsAndUsesEvidenceGroundedFinalPrompt() {
        ToolRegistry toolRegistry = mock(ToolRegistry.class);
        ToolExecutor executor = mock(ToolExecutor.class);
        ToolDefinition definition = ToolDefinition.builder()
                .name("web_search")
                .description("search")
                .parametersSchema(Map.of("type", "object"))
                .build();
        when(toolRegistry.getAllTools()).thenReturn(List.of(definition));
        when(toolRegistry.getExecutor("web_search")).thenReturn(executor);
        when(toolRegistry.executeTool(eq("web_search"), any())).thenReturn(
                ToolExecutor.ToolResult.ok("检索已完成，但没有直接证据", 1,
                        Map.of("resultCount", 10, "relevantCount", 0, "evidenceFound", false)));

        ScriptedClient client = new ScriptedClient();
        ToolCallingService service = new ToolCallingService(toolRegistry, new ObjectMapper());

        ToolCallingService.ToolCallingResult result = service.executeWithTools(
                client, "test-model", "base system prompt", "current question", List.of());

        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getFinalContent()).isEqualTo("final answer");
        assertThat(result.getToolCallRecords()).hasSize(3);
        assertThat(result.getToolCallRecords())
                .allSatisfy(record -> assertThat(record.getMetadata())
                        .containsEntry("evidenceFound", false));
        assertThat(result.getTotalTokens()).isEqualTo(4);
        verify(toolRegistry, times(3)).executeTool(eq("web_search"), any());

        LlmParam finalParam = client.params().get(3);
        assertThat(finalParam.getTools()).isNull();
        assertThat(finalParam.getSystemPrompt())
                .contains("现在进入最终回答阶段")
                .contains("不得以训练截止日期推断某事件尚未发生");
    }

    @Test
    void streamsEvidenceMetadataAndStopsAfterTheExecutionBudget() {
        ToolRegistry toolRegistry = mock(ToolRegistry.class);
        ToolExecutor executor = mock(ToolExecutor.class);
        ToolDefinition definition = ToolDefinition.builder()
                .name("web_search")
                .description("search")
                .parametersSchema(Map.of("type", "object"))
                .build();
        when(toolRegistry.getAllTools()).thenReturn(List.of(definition));
        when(toolRegistry.getExecutor("web_search")).thenReturn(executor);
        when(toolRegistry.executeTool(eq("web_search"), any())).thenReturn(
                ToolExecutor.ToolResult.ok("检索已完成，但没有直接证据", 1,
                        Map.of("resultCount", 10, "relevantCount", 0, "evidenceFound", false)));

        ScriptedClient client = new ScriptedClient();
        ToolCallingService service = new ToolCallingService(toolRegistry, new ObjectMapper());

        List<String> events = service.executeWithToolsStream(
                        client, "test-model", "base system prompt", "current question", List.of())
                .collectList()
                .block();

        assertThat(events).isNotNull();
        assertThat(events).filteredOn(event -> event.contains("\"type\":\"tool_result\""))
                .hasSize(3)
                .allSatisfy(event -> assertThat(event).contains("\"evidenceFound\":false"));
        assertThat(events).contains("final answer");
        verify(toolRegistry, times(3)).executeTool(eq("web_search"), any());
        assertThat(client.streamParams()).hasSize(1);
        assertThat(client.streamParams().get(0).getTools()).isNull();
        assertThat(client.streamParams().get(0).getSystemPrompt())
                .contains("现在进入最终回答阶段");
    }

    @Test
    void validatesAOneSearchThenDirectAnswerWithTheFinalEvidencePrompt() {
        ToolRegistry toolRegistry = mock(ToolRegistry.class);
        ToolExecutor executor = mock(ToolExecutor.class);
        ToolDefinition definition = ToolDefinition.builder()
                .name("web_search")
                .description("search")
                .parametersSchema(Map.of("type", "object"))
                .build();
        when(toolRegistry.getAllTools()).thenReturn(List.of(definition));
        when(toolRegistry.getExecutor("web_search")).thenReturn(executor);
        when(toolRegistry.executeTool(eq("web_search"), any())).thenReturn(
                ToolExecutor.ToolResult.ok("检索已完成，但没有直接证据", 1,
                        Map.of("resultCount", 10, "relevantCount", 0, "evidenceFound", false)));

        OneSearchThenTextClient client = new OneSearchThenTextClient();
        ToolCallingService service = new ToolCallingService(toolRegistry, new ObjectMapper());

        ToolCallingService.ToolCallingResult result = service.executeWithTools(
                client, "test-model", "base system prompt", "current question", List.of());

        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getFinalContent()).isEqualTo("grounded final answer");
        verify(toolRegistry).executeTool(eq("web_search"), any());
        assertThat(client.params()).hasSize(3);
        LlmParam finalParam = client.params().get(2);
        assertThat(finalParam.getTools()).isNull();
        assertThat(finalParam.getSystemPrompt())
                .contains("现在进入最终回答阶段")
                .contains("不得以训练截止日期推断某事件尚未发生");
    }

    @Test
    void doesNotPublishEventsForCallsSkippedByTheExecutionBudget() {
        ToolRegistry toolRegistry = mock(ToolRegistry.class);
        ToolExecutor executor = mock(ToolExecutor.class);
        ToolDefinition definition = ToolDefinition.builder()
                .name("web_search")
                .description("search")
                .parametersSchema(Map.of("type", "object"))
                .build();
        when(toolRegistry.getAllTools()).thenReturn(List.of(definition));
        when(toolRegistry.getExecutor("web_search")).thenReturn(executor);
        when(toolRegistry.executeTool(eq("web_search"), any())).thenReturn(
                ToolExecutor.ToolResult.ok("result", 1));

        ToolCallingService service = new ToolCallingService(toolRegistry, new ObjectMapper());
        List<String> events = service.executeWithToolsStream(
                        new OverBudgetBatchClient(), "test-model", "base system prompt",
                        "current question", List.of())
                .collectList()
                .block();

        assertThat(events).isNotNull();
        assertThat(events).filteredOn(event -> event.contains("\"type\":\"tool_call\""))
                .hasSize(3);
        assertThat(events).filteredOn(event -> event.contains("\"type\":\"tool_result\""))
                .hasSize(3);
        assertThat(events).anySatisfy(event -> assertThat(event)
                .contains("工具调用预算已用完"));
        verify(toolRegistry, times(3)).executeTool(eq("web_search"), any());
    }

    private static class ScriptedClient extends BaseLlmClient {
        private final List<LlmParam> params = new ArrayList<>();
        private final List<LlmParam> streamParams = new ArrayList<>();
        private int toolRound;

        @Override
        public LlmResponse chatSync(LlmParam param) {
            params.add(param);
            if (param.getTools() != null && !param.getTools().isEmpty()) {
                toolRound++;
                return LlmResponse.builder()
                        .toolCalls(List.of(LlmResponse.ToolCall.builder()
                                .id("call-" + toolRound)
                                .name("web_search")
                                .arguments("{\"query\":\"query-" + toolRound + "\"}")
                                .build()))
                        .tokenUsage(LlmResponse.TokenUsage.builder().totalTokens(1).build())
                        .success(true)
                        .build();
            }
            return LlmResponse.builder()
                    .content("final answer")
                    .tokenUsage(LlmResponse.TokenUsage.builder().totalTokens(1).build())
                    .success(true)
                    .build();
        }

        @Override
        public Flux<String> chatStream(LlmParam param) {
            streamParams.add(param);
            return Flux.just("final answer");
        }

        @Override
        protected boolean doHealthCheck() {
            return true;
        }

        @Override
        public void refreshConfig() {
        }

        @Override
        public String getModelName() {
            return "test-model";
        }

        @Override
        public String getProviderName() {
            return "test";
        }

        List<LlmParam> params() {
            return params;
        }

        List<LlmParam> streamParams() {
            return streamParams;
        }
    }

    private static class OneSearchThenTextClient extends BaseLlmClient {
        private final List<LlmParam> params = new ArrayList<>();
        private int toolRound;

        @Override
        public LlmResponse chatSync(LlmParam param) {
            params.add(param);
            if (param.getTools() != null && !param.getTools().isEmpty()) {
                toolRound++;
                if (toolRound == 1) {
                    return LlmResponse.builder()
                            .toolCalls(List.of(LlmResponse.ToolCall.builder()
                                    .id("call-1")
                                    .name("web_search")
                                    .arguments("{\"query\":\"query-1\"}")
                                    .build()))
                            .success(true)
                            .build();
                }
                return LlmResponse.builder()
                        .content("unverified direct answer")
                        .success(true)
                        .build();
            }
            return LlmResponse.builder()
                    .content("grounded final answer")
                    .success(true)
                    .build();
        }

        @Override
        public Flux<String> chatStream(LlmParam param) {
            return Flux.just("grounded final answer");
        }

        @Override
        protected boolean doHealthCheck() {
            return true;
        }

        @Override
        public void refreshConfig() {
        }

        @Override
        public String getModelName() {
            return "test-model";
        }

        @Override
        public String getProviderName() {
            return "test";
        }

        List<LlmParam> params() {
            return params;
        }
    }

    private static class OverBudgetBatchClient extends BaseLlmClient {
        @Override
        public LlmResponse chatSync(LlmParam param) {
            return LlmResponse.builder()
                    .toolCalls(List.of(
                            toolCall("call-1"), toolCall("call-2"),
                            toolCall("call-3"), toolCall("call-4")))
                    .success(true)
                    .build();
        }

        @Override
        public Flux<String> chatStream(LlmParam param) {
            return Flux.just("final answer");
        }

        @Override
        protected boolean doHealthCheck() {
            return true;
        }

        @Override
        public void refreshConfig() {
        }

        @Override
        public String getModelName() {
            return "test-model";
        }

        @Override
        public String getProviderName() {
            return "test";
        }

        private LlmResponse.ToolCall toolCall(String id) {
            return LlmResponse.ToolCall.builder()
                    .id(id)
                    .name("web_search")
                    .arguments("{\"query\":\"query\"}")
                    .build();
        }
    }
}
