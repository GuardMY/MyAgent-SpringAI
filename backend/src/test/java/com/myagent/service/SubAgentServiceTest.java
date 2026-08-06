package com.myagent.service;

import com.myagent.config.SubAgentConfig;
import com.myagent.core.llm.BaseLlmClient;
import com.myagent.core.llm.LlmClientFactory;
import com.myagent.service.ToolCallingService.ToolCallingOptions;
import com.myagent.service.ToolCallingService.ToolCallingResult;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SubAgentServiceTest {

    @Test
    void nestingIsAllowedUpToConfiguredDepthThenRunSubagentIsRemoved() {
        LlmClientFactory clientFactory = mock(LlmClientFactory.class);
        ToolCallingService toolCallingService = mock(ToolCallingService.class);
        BaseLlmClient client = mock(BaseLlmClient.class);
        SubAgentConfig config = new SubAgentConfig();
        config.setMaxDepth(2);

        when(clientFactory.getDefaultClient()).thenReturn(client);
        when(client.getModelName()).thenReturn("test-model");
        when(client.getProviderName()).thenReturn("test-provider");
        when(toolCallingService.hasAvailableToolsExcept(anySet())).thenReturn(true);

        List<Set<String>> exclusions = new ArrayList<>();
        SubAgentService service = new SubAgentService(clientFactory, toolCallingService, config);
        when(toolCallingService.executeWithTools(eq(client), eq("test-model"), anyString(),
                anyString(), anyList(), any(ToolCallingOptions.class)))
                .thenAnswer(invocation -> {
                    ToolCallingOptions options = invocation.getArgument(5);
                    exclusions.add(options.excludedTools());
                    // 模拟当前子 Agent 在工具循环中又调用了一次 run_subagent
                    SubAgentService.SubAgentResult inner =
                            service.run("inner task", null, null);
                    return ToolCallingResult.builder()
                            .finalContent(inner.content())
                            .success(true)
                            .toolCallRecords(List.of())
                            .build();
                });

        SubAgentService.SubAgentResult result = service.run("outer task", null, null);

        assertThat(result.content()).contains("嵌套层级已达上限");
        assertThat(exclusions).hasSize(2);
        // 第 1 层子 Agent 仍可继续委派；第 2 层不再暴露 run_subagent
        assertThat(exclusions.get(0)).isEmpty();
        assertThat(exclusions.get(1)).contains("run_subagent");
    }
}
