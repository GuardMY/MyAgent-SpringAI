package com.myagent.controller;

import com.myagent.core.memory.MemoryEntry;
import com.myagent.core.memory.MemoryManager;
import com.myagent.dao.dto.ApiResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 记忆管理控制器
 */
@RestController
@RequestMapping("/api/memory")
@RequiredArgsConstructor
@CrossOrigin(origins = "*")
public class MemoryController {

    private final MemoryManager memoryManager;

    /**
     * 查看会话记忆
     */
    @GetMapping("/{sessionId}")
    public ApiResponse<Map<String, List<MemoryEntry>>> getMemory(
            @PathVariable String sessionId,
            @RequestParam(defaultValue = "default") String userId) {
        Map<String, List<MemoryEntry>> memories = memoryManager.getAllMemories(sessionId, userId);
        return ApiResponse.success(memories);
    }

    /**
     * 清除会话记忆
     */
    @DeleteMapping("/{sessionId}")
    public ApiResponse<Void> clearMemory(
            @PathVariable String sessionId,
            @RequestParam(defaultValue = "default") String userId) {
        memoryManager.clearSession(sessionId, userId);
        return ApiResponse.success();
    }

    /**
     * 获取记忆统计
     */
    @GetMapping("/stats")
    public ApiResponse<Map<String, Object>> getStats(
            @RequestParam(defaultValue = "default") String sessionId,
            @RequestParam(defaultValue = "default") String userId) {
        return ApiResponse.success(memoryManager.getMemoryStats(sessionId, userId));
    }
}
