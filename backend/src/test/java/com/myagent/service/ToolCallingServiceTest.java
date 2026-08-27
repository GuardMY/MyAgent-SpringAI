package com.myagent.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.myagent.config.ContextConfig;
import com.myagent.config.ToolCallingConfig;
import com.myagent.core.llm.BaseLlmClient;
import com.myagent.core.llm.LlmParam;
import com.myagent.core.llm.LlmResponse;
import com.myagent.plugin.tool.ToolDefinition;
import com.myagent.plugin.tool.ToolExecutor;
import com.myagent.plugin.tool.ToolRegistry;
import com.myagent.plugin.tool.ToolResultStore;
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
    void sendsOnlyRoutedToolSchemasAfterTheSummaryOnlyRouterRequest() {
        ToolRegistry toolRegistry = mock(ToolRegistry.class);
        ToolExecutor executor = mock(ToolExecutor.class);
        ToolDefinition webSearch = ToolDefinition.builder()
                .name("web_search")
                .description("search the web")
                .parametersSchema(Map.of("type", "object", "properties", Map.of("query", Map.of("type", "string"))))
                .build();
        ToolDefinition sendEmail = ToolDefinition.builder()
                .name("send_email")
                .description("send an email")
                .parametersSchema(Map.of("type", "object", "properties", Map.of("to", Map.of("type", "string"))))
                .build();
        when(toolRegistry.getAllTools()).thenReturn(List.of(webSearch, sendEmail));
        when(toolRegistry.getExecutor("web_search")).thenReturn(executor);
        when(toolRegistry.getExecutor("send_email")).thenReturn(executor);

        CandidateRoutingClient client = new CandidateRoutingClient();
        ToolCallingService service = new ToolCallingService(
                toolRegistry, new ObjectMapper(), new ContextConfig(),
                new ToolCallingConfig(), new ToolResultStore());

        ToolCallingService.ToolCallingResult result = service.executeWithTools(
                client, "test-model", "base system prompt", "search today's news", List.of());

        assertThat(result.getFinalContent()).isEqualTo("answer");
        assertThat(client.params()).hasSize(2);
        assertThat(client.params().get(0).getTools()).isNull();
        assertThat(client.params().get(0).getSystemPrompt()).contains("web_search").contains("send_email");
        assertThat(client.params().get(1).getTools()).hasSize(1);
        @SuppressWarnings("unchecked")
        Map<String, Object> function = (Map<String, Object>) client.params().get(1).getTools().get(0).get("function");
        assertThat(function).containsEntry("name", "web_search");
    }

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
        ToolCallingService service = new ToolCallingService(
                toolRegistry, new ObjectMapper(), new ContextConfig(),
                new ToolCallingConfig(), new ToolResultStore());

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

        LlmParam finalParam = client.params().get(4);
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
        ToolCallingService service = new ToolCallingService(
                toolRegistry, new ObjectMapper(), new ContextConfig(),
                new ToolCallingConfig(), new ToolResultStore());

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
        ToolCallingService service = new ToolCallingService(
                toolRegistry, new ObjectMapper(), new ContextConfig(),
                new ToolCallingConfig(), new ToolResultStore());

        ToolCallingService.ToolCallingResult result = service.executeWithTools(
                client, "test-model", "base system prompt", "current question", List.of());

        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getFinalContent()).isEqualTo("grounded final answer");
        verify(toolRegistry).executeTool(eq("web_search"), any());
        assertThat(client.params()).hasSize(4);
        LlmParam finalParam = client.params().get(3);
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

        ToolCallingService service = new ToolCallingService(
                toolRegistry, new ObjectMapper(), new ContextConfig(),
                new ToolCallingConfig(), new ToolResultStore());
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

    @Test
    void reusesResultForDuplicateToolCallWithinOneRequest() {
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

        ToolCallingService service = new ToolCallingService(
                toolRegistry, new ObjectMapper(), new ContextConfig(),
                new ToolCallingConfig(), new ToolResultStore());

        ToolCallingService.ToolCallingResult result = service.executeWithTools(
                new DuplicateCallClient(), "test-model", "base system prompt",
                "current question", List.of());

        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getFinalContent()).isEqualTo("final answer");
        assertThat(result.getToolCallRecords()).hasSize(1);
        verify(toolRegistry, times(1)).executeTool(eq("web_search"), any());
    }

    @Test
    void blocksUnapprovedToolBeforeExecution() {
        ToolRegistry toolRegistry = mock(ToolRegistry.class);
        ToolExecutor executor = mock(ToolExecutor.class);
        ToolDefinition definition = ToolDefinition.builder()
                .name("send_email")
                .description("send email")
                .parametersSchema(Map.of("type", "object"))
                .requiresApproval(true)
                .build();
        when(toolRegistry.getAllTools()).thenReturn(List.of(definition));
        when(toolRegistry.getExecutor("send_email")).thenReturn(executor);
        when(toolRegistry.getTool("send_email")).thenReturn(definition);

        ToolCallingConfig config = new ToolCallingConfig();
        config.setApprovalPolicy("block-unapproved");
        ToolCallingService service = new ToolCallingService(
                toolRegistry, new ObjectMapper(), new ContextConfig(),
                config, new ToolResultStore());

        ToolCallingService.ToolCallingResult result = service.executeWithTools(
                new SingleCallClient(), "test-model", "base system prompt",
                "current question", List.of());

        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getFinalContent()).isEqualTo("final answer");
        assertThat(result.getToolCallRecords()).hasSize(1);
        assertThat(result.getToolCallRecords().get(0).isSuccess()).isFalse();
        assertThat(result.getToolCallRecords().get(0).getResult())
                .contains("需要审批");
        verify(toolRegistry, org.mockito.Mockito.never()).executeTool(eq("send_email"), any());
    }

    @Test
    void stopsWhenTotalTokenBudgetExceeded() {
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

        ToolCallingConfig config = new ToolCallingConfig();
        config.setMaxTotalTokens(1);
        ToolCallingService service = new ToolCallingService(
                toolRegistry, new ObjectMapper(), new ContextConfig(),
                config, new ToolResultStore());

        ToolCallingService.ToolCallingResult result = service.executeWithTools(
                new BudgetExceededClient(), "test-model", "base system prompt",
                "current question", List.of());

        assertThat(result.isSuccess()).isFalse();
        assertThat(result.getFinalContent()).contains("Token 预算已用完");
        assertThat(result.getToolCallRecords()).isEmpty();
        verify(toolRegistry, org.mockito.Mockito.never()).executeTool(eq("web_search"), any());
    }

    @Test
    void streamReusesResultForDuplicateToolCall() {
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

        ToolCallingService service = new ToolCallingService(
                toolRegistry, new ObjectMapper(), new ContextConfig(),
                new ToolCallingConfig(), new ToolResultStore());

        List<String> events = service.executeWithToolsStream(
                        new DuplicateCallClient(), "test-model", "base system prompt",
                        "current question", List.of())
                .collectList()
                .block();

        assertThat(events).isNotNull();
        assertThat(events).anySatisfy(event -> assertThat(event)
                .contains("检测到重复工具调用，复用已有结果"));
        verify(toolRegistry, times(1)).executeTool(eq("web_search"), any());
    }

    @Test
    void streamBlocksUnapprovedTool() {
        ToolRegistry toolRegistry = mock(ToolRegistry.class);
        ToolExecutor executor = mock(ToolExecutor.class);
        ToolDefinition definition = ToolDefinition.builder()
                .name("send_email")
                .description("send email")
                .parametersSchema(Map.of("type", "object"))
                .requiresApproval(true)
                .build();
        when(toolRegistry.getAllTools()).thenReturn(List.of(definition));
        when(toolRegistry.getExecutor("send_email")).thenReturn(executor);
        when(toolRegistry.getTool("send_email")).thenReturn(definition);

        ToolCallingService service = new ToolCallingService(
                toolRegistry, new ObjectMapper(), new ContextConfig(),
                new ToolCallingConfig(), new ToolResultStore());

        List<String> events = service.executeWithToolsStream(
                        new SingleCallClient(), "test-model", "base system prompt",
                        "current question", List.of())
                .collectList()
                .block();

        assertThat(events).isNotNull();
        assertThat(events).anySatisfy(event -> assertThat(event)
                .contains("工具需要审批，已被阻止执行: send_email"));
        verify(toolRegistry, org.mockito.Mockito.never()).executeTool(eq("send_email"), any());
    }

    private static boolean isToolRouter(LlmParam param) {
        return param.getSystemPrompt() != null && param.getSystemPrompt().contains("你是工具路由器");
    }

    private static LlmResponse toolRouterResponse(String toolName) {
        return LlmResponse.builder().content("{\"tools\":[\"" + toolName + "\"]}")
                .success(true).build();
    }

    private static class ScriptedClient extends BaseLlmClient {
        private final List<LlmParam> params = new ArrayList<>();
        private final List<LlmParam> streamParams = new ArrayList<>();
        private int toolRound;

        @Override
        public LlmResponse chatSync(LlmParam param) {
            params.add(param);
            if (isToolRouter(param)) {
                return toolRouterResponse("web_search");
            }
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

    private static class CandidateRoutingClient extends BaseLlmClient {
        private final List<LlmParam> params = new ArrayList<>();

        @Override
        public LlmResponse chatSync(LlmParam param) {
            params.add(param);
            if (isToolRouter(param)) {
                return toolRouterResponse("web_search");
            }
            return LlmResponse.builder().content("answer").success(true).build();
        }

        @Override
        public Flux<String> chatStream(LlmParam param) {
            return Flux.just("answer");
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

    private static class OneSearchThenTextClient extends BaseLlmClient {
        private final List<LlmParam> params = new ArrayList<>();
        private int toolRound;

        @Override
        public LlmResponse chatSync(LlmParam param) {
            params.add(param);
            if (isToolRouter(param)) {
                return toolRouterResponse("web_search");
            }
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
            if (isToolRouter(param)) {
                return toolRouterResponse("web_search");
            }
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

    private static class DuplicateCallClient extends BaseLlmClient {
        private int toolRound;

        @Override
        public LlmResponse chatSync(LlmParam param) {
            if (isToolRouter(param)) {
                return toolRouterResponse("web_search");
            }
            if (param.getTools() != null && !param.getTools().isEmpty()) {
                toolRound++;
                return LlmResponse.builder()
                        .toolCalls(List.of(LlmResponse.ToolCall.builder()
                                .id("call-dup-" + toolRound)
                                .name("web_search")
                                .arguments("{\"query\":\"same-query\"}")
                                .build()))
                        .tokenUsage(LlmResponse.TokenUsage.builder().totalTokens(1).build())
                        .success(true)
                        .build();
            }
            return LlmResponse.builder()
                    .content("final answer")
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
    }

    private static class SingleCallClient extends BaseLlmClient {
        private boolean calledTool;

        @Override
        public LlmResponse chatSync(LlmParam param) {
            if (isToolRouter(param)) {
                return toolRouterResponse("send_email");
            }
            if (param.getTools() != null && !param.getTools().isEmpty() && !calledTool) {
                calledTool = true;
                return LlmResponse.builder()
                        .toolCalls(List.of(LlmResponse.ToolCall.builder()
                                .id("call-1")
                                .name("send_email")
                                .arguments("{\"to\":\"a@b.com\",\"subject\":\"hi\",\"content\":\"hello\"}")
                                .build()))
                        .success(true)
                        .build();
            }
            return LlmResponse.builder()
                    .content("final answer")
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
    }

    private static class BudgetExceededClient extends BaseLlmClient {
        @Override
        public LlmResponse chatSync(LlmParam param) {
            if (isToolRouter(param)) {
                return toolRouterResponse("web_search");
            }
            return LlmResponse.builder()
                    .toolCalls(List.of(LlmResponse.ToolCall.builder()
                            .id("call-1")
                            .name("web_search")
                            .arguments("{\"query\":\"query\"}")
                            .build()))
                    .tokenUsage(LlmResponse.TokenUsage.builder().totalTokens(1).build())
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
    }
}
