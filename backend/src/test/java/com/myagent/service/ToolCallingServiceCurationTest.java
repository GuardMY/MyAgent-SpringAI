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
import com.myagent.plugin.tool.impl.ToolResultLookupTool;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ToolCallingServiceCurationTest {

    @Test
    void largeToolResultsAreStoredAndFetchedOnDemand() {
        ToolRegistry toolRegistry = mock(ToolRegistry.class);
        ToolExecutor executor = mock(ToolExecutor.class);
        ToolDefinition definition = ToolDefinition.builder()
                .name("file_reader")
                .description("read file")
                .parametersSchema(Map.of("type", "object"))
                .build();
        String fullContent = "文件正文".repeat(1200); // 7200 字符，超过 4000 阈值
        when(toolRegistry.getAllTools()).thenReturn(List.of(definition));
        when(toolRegistry.getExecutor("file_reader")).thenReturn(executor);
        when(toolRegistry.executeTool(eq("file_reader"), any())).thenReturn(
                ToolExecutor.ToolResult.ok(fullContent, 1));

        ToolResultStore store = new ToolResultStore();
        ToolCallingService service = new ToolCallingService(
                toolRegistry, new ObjectMapper(), new ContextConfig(),
                new ToolCallingConfig(), store);
        CuratedClient client = new CuratedClient();

        ToolCallingService.ToolCallingResult result = service.executeWithTools(
                client, "test-model", "base system prompt", "读一下文件", List.of());

        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getToolCallRecords()).hasSize(1);
        assertThat(result.getToolCallRecords().get(0).getResult())
                .contains("完整结果已暂存")
                .doesNotContain(fullContent);
        String resultId = (String) result.getToolCallRecords().get(0).getMetadata().get("resultId");
        assertThat(resultId).isNotBlank();
        assertThat(store.size()).isEqualTo(1);

        // 最终 LLM 请求中的 tool 消息只包含预览 + result_id，不再携带完整内容
        LlmParam finalParam = client.params().get(2);
        Map<String, String> toolMsg = finalParam.getMessages().stream()
                .filter(m -> "tool".equals(m.get("role")))
                .findFirst()
                .orElseThrow();
        assertThat(toolMsg.get("content")).contains(resultId)
                .doesNotContain(fullContent);

        // 模型可以按需取回完整结果
        ToolResultLookupTool lookup = new ToolResultLookupTool(store);
        ToolExecutor.ToolResult fetched = lookup.execute(Map.of("result_id", resultId));
        assertThat(fetched.success()).isTrue();
        assertThat(fetched.content()).isEqualTo(fullContent);
    }

    private static class CuratedClient extends BaseLlmClient {
        private final List<LlmParam> params = new ArrayList<>();
        private boolean calledTool;

        @Override
        public LlmResponse chatSync(LlmParam param) {
            params.add(param);
            if (param.getSystemPrompt() != null && param.getSystemPrompt().contains("你是工具路由器")) {
                return LlmResponse.builder().content("{\"tools\":[\"file_reader\"]}")
                        .success(true).build();
            }
            if (param.getTools() != null && !param.getTools().isEmpty() && !calledTool) {
                calledTool = true;
                return LlmResponse.builder()
                        .toolCalls(List.of(LlmResponse.ToolCall.builder()
                                .id("call-1")
                                .name("file_reader")
                                .arguments("{\"file_path\":\"/tmp/x.txt\"}")
                                .build()))
                        .tokenUsage(LlmResponse.TokenUsage.builder().totalTokens(1).build())
                        .success(true)
                        .build();
            }
            if (param.getTools() != null && !param.getTools().isEmpty()) {
                return LlmResponse.builder()
                        .content("已读取文件")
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
            params.add(param);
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

        boolean calledTool() {
            return calledTool;
        }
    }
}
