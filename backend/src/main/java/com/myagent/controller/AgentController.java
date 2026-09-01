package com.myagent.controller;

import com.myagent.dao.dto.ApiResponse;
import com.myagent.core.llm.LlmHealthService;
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
    private final LlmHealthService llmHealthService;

    /**
     * 获取Agent运行状态
     */
    @GetMapping("/status")
    public ApiResponse<Map<String, Object>> getStatus() {
        return ApiResponse.success(agentService.getAgentStatus());
    }

    /**
     * 由已登录的前端页面在首次加载时触发模型健康检查。
     */
    @PostMapping("/health")
    public ApiResponse<Void> refreshHealth() {
        llmHealthService.refreshAll();
        return ApiResponse.success();
    }

}
