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

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ToolCallingServiceTimeoutTest {

    @Test
    void streamDeadlineIncludesSynchronousToolRouting() {
        ToolRegistry toolRegistry = mock(ToolRegistry.class);
        ToolExecutor executor = mock(ToolExecutor.class);
        ToolDefinition definition = ToolDefinition.builder()
                .name("web_search")
                .description("search the web")
                .parametersSchema(Map.of("type", "object"))
                .build();
        when(toolRegistry.getAllTools()).thenReturn(List.of(definition));
        when(toolRegistry.getExecutor("web_search")).thenReturn(executor);

        ToolCallingConfig config = new ToolCallingConfig();
        config.setRequestTimeoutMs(10);
        DelayedRouterClient client = new DelayedRouterClient();
        ToolCallingService service = new ToolCallingService(
                toolRegistry, new ObjectMapper(), new ContextConfig(), config, new ToolResultStore());

        List<String> events = service.executeWithToolsStream(
                        client, "test-model", "system", "question", List.of())
                .collectList()
                .block(Duration.ofSeconds(2));

        assertThat(events).isNotNull();
        assertThat(events).isNotEmpty();
        assertThat(events.get(0))
                .contains("\"type\":\"status\"")
                .contains("正在分析请求并选择工具");
        assertThat(events).anySatisfy(event -> assertThat(event).contains("请求处理超时"));
        assertThat(client.streamCalled).isFalse();
    }

    private static final class DelayedRouterClient extends BaseLlmClient {
        private boolean streamCalled;

        @Override
        public LlmResponse chatSync(LlmParam param) {
            // The router is intentionally slow; its elapsed time must consume the request budget.
            if (param.getMaxTokens() != null && param.getMaxTokens() == 128) {
                try {
                    Thread.sleep(75);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
                return LlmResponse.builder()
                        .content("{\"tools\":[]}")
                        .success(true)
                        .build();
            }
            return LlmResponse.builder().content("unexpected sync call").success(true).build();
        }

        @Override
        public Flux<String> chatStream(LlmParam param) {
            streamCalled = true;
            return Flux.just("unexpected final answer");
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
