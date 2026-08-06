package com.myagent.controller;

import com.myagent.core.memory.MemoryEntry;
import com.myagent.core.memory.MemoryManager;
import com.myagent.common.exception.BusinessException;
import com.myagent.dao.dto.ApiResponse;
import com.myagent.plugin.auth.AuthenticationContext;
import com.myagent.service.ChatService;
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
    private final ChatService chatService;

    /**
     * 查看会话记忆
     */
    @GetMapping("/{sessionId}")
    public ApiResponse<Map<String, List<MemoryEntry>>> getMemory(
            @PathVariable String sessionId,
            @RequestParam(defaultValue = "default") String userId) {
        String authenticatedUserId = AuthenticationContext.currentUserIdOr(userId);
        assertSessionOwner(sessionId, authenticatedUserId);
        Map<String, List<MemoryEntry>> memories = memoryManager.getAllMemories(
                sessionId, authenticatedUserId);
        return ApiResponse.success(memories);
    }

    /**
     * 清除会话记忆
     */
    @DeleteMapping("/{sessionId}")
    public ApiResponse<Void> clearMemory(
            @PathVariable String sessionId,
            @RequestParam(defaultValue = "default") String userId) {
        String authenticatedUserId = AuthenticationContext.currentUserIdOr(userId);
        assertSessionOwner(sessionId, authenticatedUserId);
        memoryManager.clearSession(sessionId, authenticatedUserId);
        return ApiResponse.success();
    }

    /**
     * 获取记忆统计
     */
    @GetMapping("/stats")
    public ApiResponse<Map<String, Object>> getStats(
            @RequestParam(defaultValue = "default") String sessionId,
            @RequestParam(defaultValue = "default") String userId) {
        String authenticatedUserId = AuthenticationContext.currentUserIdOr(userId);
        assertSessionOwner(sessionId, authenticatedUserId);
        return ApiResponse.success(memoryManager.getMemoryStats(
                sessionId, authenticatedUserId));
    }

    private void assertSessionOwner(String sessionId, String userId) {
        try {
            long numericSessionId = Long.parseLong(sessionId);
            if (!chatService.isSessionOwnedBy(numericSessionId, userId)) {
                throw new BusinessException(404, "会话不存在");
            }
        } catch (NumberFormatException ignored) {
            // The legacy "default" view only exposes the current user's
            // long-term memory; it has no persisted chat session to own.
        }
    }
}
