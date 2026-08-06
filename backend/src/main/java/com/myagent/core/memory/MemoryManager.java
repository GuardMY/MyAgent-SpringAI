package com.myagent.core.memory;

import com.myagent.core.memory.impl.InstantMemory;
import com.myagent.core.memory.impl.LongTermMemory;
import com.myagent.core.memory.impl.ShortTermMemory;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * 记忆管理器 — 会话历史、瞬时状态和长期记忆统一调度
 *
 * 核心职责：
 * 1. 协调瞬时状态、数据库会话历史和长期记忆
 * 2. 记忆权重打分与遗忘机制
 * 3. 记忆沉淀 (短期→长期)
 * 4. 为上下文管理器提供优化后的记忆列表
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MemoryManager {

    private final InstantMemory instantMemory;
    private final ShortTermMemory shortTermMemory;
    private final LongTermMemory longTermMemory;
    private final MemoryWeight memoryWeight;

    /** 遗忘阈值：权重低于此值的记忆会被标记遗忘 */
    private static final double FORGET_THRESHOLD = 0.15;

    /**
     * 保存当前 JVM 的瞬时状态。完整会话历史已由 ChatController 写入数据库，
     * 因此不能在这里再次写入短期记忆。
     */
    public void saveMessage(String sessionId, String role, String content) {
        instantMemory.save(sessionId, role, content);
    }

    /**
     * 加载数据库中的会话历史。历史和长期记忆由不同调用方使用，避免将同一轮对话
     * 同时作为 history 与 memory 放入模型上下文。
     */
    public List<MemoryEntry> loadConversationHistory(String sessionId, int maxTokens) {
        return shortTermMemory.recall(sessionId, maxTokens);
    }

    /**
     * 加载长期记忆供 ContextManager 作为补充上下文使用。
     */
    public List<MemoryEntry> loadLongTermMemories(String userId, int maxTokens) {
        List<MemoryEntry> result = new ArrayList<>(longTermMemory.recall(
                userId != null ? userId : "default", maxTokens));
        result.forEach(entry -> {
            double newWeight = memoryWeight.calculate(entry);
            entry.setWeight(newWeight);
        });
        // 权重相同按 id 升序，保证跨轮次记忆块顺序稳定（避免缓存前缀抖动）
        result.sort(Comparator.comparingDouble(MemoryEntry::getWeight)
                .reversed()
                .thenComparing(MemoryEntry::getId, Comparator.nullsLast(Comparator.naturalOrder())));

        log.debug("Long-term memories loaded: user={}, entries={}", userId, result.size());
        return result;
    }

    /**
     * Backward-compatible alias for callers that request memory enrichment.
     */
    public List<MemoryEntry> loadMemories(String sessionId, int maxTokens, String userId) {
        return loadLongTermMemories(userId, maxTokens);
    }

    /**
     * 记忆沉淀 — 将高价值会话历史转移到长期记忆。
     */
    public void consolidate(String sessionId, String userId) {
        List<MemoryEntry> shortEntries = loadConversationHistory(sessionId, 100000);

        int consolidated = 0;
        for (MemoryEntry entry : shortEntries) {
            if (memoryWeight.shouldPersistToLongTerm(entry)) {
                longTermMemory.save(
                        userId != null ? userId : "default",
                        entry.getRole(),
                        entry.getContent()
                );
                consolidated++;
            }
        }

        if (consolidated > 0) {
            log.info("Memory consolidated: session={}, entries={}", sessionId, consolidated);
        }
    }

    /**
     * 执行遗忘检查 — 清理 JVM 瞬时状态。会话历史是持久化数据，不按 TTL 自动删除。
     */
    public void forgetCheck(String sessionId) {
        List<MemoryEntry> instantEntries = instantMemory.recall(sessionId, 100000);
        for (MemoryEntry entry : instantEntries) {
            if (memoryWeight.shouldForget(entry, FORGET_THRESHOLD)) {
                instantMemory.forget(sessionId, entry.getId());
                log.debug("Forgot instant memory: {}", entry.getId());
            }
        }
    }

    /**
     * 清除会话所有记忆 (会话结束)。这会删除该会话的持久化聊天历史。
     */
    public void clearSession(String sessionId, String userId) {
        consolidate(sessionId, userId);
        instantMemory.clear(sessionId);
        shortTermMemory.clear(sessionId);

        log.info("Session memory cleared: session={}, user={}", sessionId, userId);
    }

    /**
     * 获取记忆统计信息
     */
    public Map<String, Object> getMemoryStats(String sessionId, String userId) {
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("instant_count", instantMemory.size(sessionId));
        stats.put("short_term_count", shortTermMemory.size(sessionId));
        stats.put("long_term_count", longTermMemory.size(userId != null ? userId : "default"));
        return stats;
    }

    /**
     * 将记忆列表格式化为上下文字符串
     */
    public String formatAsContext(List<MemoryEntry> entries) {
        if (entries == null || entries.isEmpty()) {
            return "";
        }

        StringBuilder sb = new StringBuilder();
        sb.append("## 相关记忆\n");

        int counter = 0;
        for (MemoryEntry entry : entries) {
            if (counter >= 20) break;
            sb.append("- ").append(entry.getContent()).append("\n");
            counter++;
        }

        return sb.toString();
    }

    /**
     * 获取指定会话的所有记忆 (用于管理界面展示)
     */
    public Map<String, List<MemoryEntry>> getAllMemories(String sessionId, String userId) {
        Map<String, List<MemoryEntry>> all = new LinkedHashMap<>();
        all.put("instant", instantMemory.recall(sessionId, 100000));
        all.put("short_term", loadConversationHistory(sessionId, 100000));
        all.put("long_term", loadLongTermMemories(userId, 100000));
        return all;
    }
}
