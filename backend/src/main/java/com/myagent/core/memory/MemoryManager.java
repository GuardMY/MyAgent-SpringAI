package com.myagent.core.memory;

import com.myagent.common.util.TokenUtil;
import com.myagent.core.memory.impl.InstantMemory;
import com.myagent.core.memory.impl.LongTermMemory;
import com.myagent.core.memory.impl.ShortTermMemory;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

/**
 * 记忆管理器 — 三级记忆统一调度
 *
 * 核心职责：
 * 1. 协调瞬时/短期/长期三级记忆的读写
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

    /** 长期记忆在上下文中保留的Token占比 */
    private static final double LONG_TERM_TOKEN_RATIO = 0.2;

    /**
     * 保存对话记忆 (同时写入瞬时+短期记忆)
     */
    public void saveMessage(String sessionId, String role, String content) {
        instantMemory.save(sessionId, role, content);
        shortTermMemory.save(sessionId, role, content);
    }

    /**
     * 加载会话记忆 (为上下文组装提供优化后的记忆)
     *
     * @param sessionId 会话ID
     * @param maxTokens 上下文可用总Token数
     * @param userId    用户ID (用于长期记忆查询)
     * @return 优化排序后的记忆列表
     */
    public List<MemoryEntry> loadMemories(String sessionId, int maxTokens, String userId) {
        // 1. 长期记忆分配20%的Token配额
        int longTermTokens = (int) (maxTokens * LONG_TERM_TOKEN_RATIO);
        int shortTermTokens = maxTokens - longTermTokens;

        // 2. 加载长期记忆 (高权重优先)
        List<MemoryEntry> longTermEntries = longTermMemory.recall(
                userId != null ? userId : "default", longTermTokens);

        // 3. 加载短期记忆 (Redis中完整上下文)
        List<MemoryEntry> shortTermEntries = shortTermMemory.recall(sessionId, shortTermTokens);

        // 4. 加载瞬时记忆 (最新对话片段)
        List<MemoryEntry> instantEntries = instantMemory.recall(sessionId,
                shortTermTokens / 2); // 瞬时记忆最多占短期的一半

        // 5. 合并、去重、重新计算权重并排序
        Map<String, MemoryEntry> merged = new LinkedHashMap<>();

        for (MemoryEntry entry : instantEntries) {
            merged.put(entry.getId(), entry);
        }
        for (MemoryEntry entry : shortTermEntries) {
            merged.putIfAbsent(entry.getId(), entry);
        }
        for (MemoryEntry entry : longTermEntries) {
            merged.putIfAbsent(entry.getId(), entry);
        }

        List<MemoryEntry> result = new ArrayList<>(merged.values());

        // 重新计算权重并排序
        result.forEach(e -> {
            double newWeight = memoryWeight.calculate(e);
            e.setWeight(newWeight);
        });
        result.sort(Comparator.comparingDouble(MemoryEntry::getWeight).reversed());

        log.debug("Memory loaded: session={}, total_entries={}, instant={}, short={}, long={}",
                sessionId, result.size(), instantEntries.size(),
                shortTermEntries.size(), longTermEntries.size());

        return result;
    }

    /**
     * 记忆沉淀 — 将高价值短期记忆转移到长期记忆
     */
    public void consolidate(String sessionId, String userId) {
        List<MemoryEntry> shortEntries = shortTermMemory.recall(sessionId, 100000);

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
     * 执行遗忘检查 — 清理低权重过期记忆
     */
    public void forgetCheck(String sessionId) {
        // 检查瞬时记忆
        List<MemoryEntry> instantEntries = instantMemory.recall(sessionId, 100000);
        for (MemoryEntry entry : instantEntries) {
            if (memoryWeight.shouldForget(entry, FORGET_THRESHOLD)) {
                instantMemory.forget(sessionId, entry.getId());
                log.debug("Forgot instant memory: {}", entry.getId());
            }
        }

        // 短期记忆随时间自然过期 (Redis TTL)
        // 长期记忆通过定时任务归档
    }

    /**
     * 清除会话所有记忆 (会话结束)
     */
    public void clearSession(String sessionId, String userId) {
        // 先沉淀有价值的记忆到长期
        consolidate(sessionId, userId);

        // 清除瞬时和短期记忆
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
            if (counter >= 20) break; // 最多20条记忆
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
        all.put("short_term", shortTermMemory.recall(sessionId, 100000));
        all.put("long_term", longTermMemory.recall(userId != null ? userId : "default", 100000));
        return all;
    }
}
