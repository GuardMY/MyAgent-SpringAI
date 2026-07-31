package com.myagent.controller;

import com.myagent.core.llm.LlmClientFactory;
import com.myagent.dao.dto.ApiResponse;
import com.myagent.service.AgentService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * Agent管理控制器
 */
@RestController
@RequestMapping("/api/agent")
@RequiredArgsConstructor
@CrossOrigin(origins = "*")
public class AgentController {

    private final AgentService agentService;
    private final LlmClientFactory llmClientFactory;

    /**
     * 获取Agent运行状态
     */
    @GetMapping("/status")
    public ApiResponse<Map<String, Object>> getStatus() {
        return ApiResponse.success(agentService.getAgentStatus());
    }

    /**
     * 切换默认LLM提供商
     */
    @PutMapping("/config")
    public ApiResponse<Void> updateConfig(@RequestBody Map<String, String> body) {
        String provider = body.get("defaultProvider");
        if (provider != null && !provider.isBlank()) {
            llmClientFactory.switchDefaultProvider(provider);
        }
        return ApiResponse.success();
    }
}
