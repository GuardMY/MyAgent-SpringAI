package com.myagent.core.context;

import com.myagent.config.ContextConfig;
import com.myagent.core.memory.MemoryEntry;
import com.myagent.core.memory.MemoryManager;
import lombok.Builder;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.stream.Collectors;

/**
 * 上下文管理器 — 上下文窗口智能管理核心
 *
 * 职责：
 * 1. 构建完整对话上下文 (系统提示 + 记忆 + 历史对话)
 * 2. 上下文Token水位监控
 * 3. 智能裁剪 (保留高优先级，剔除低权重)
 * 4. 超长场景触发LLM压缩
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ContextManager {

    private final ContextConfig contextConfig;
    private final TokenCounter tokenCounter;
    private final ContextCompressor compressor;
    private final MemoryManager memoryManager;
    private final SessionContextStore sessionContextStore;

    /** 上下文消息的结构 */
    @Data
    @Builder
    public static class ContextMessage {
        private String role;
        private String content;
        private int priority;     // 越高越重要
        private String source;    // system_prompt / memory / history / latest
        /** 该消息是否为稳定缓存前缀的断点（provider 支持时映射为 cache_control / prompt_cache_breakpoint） */
        @Builder.Default
        private boolean cacheBreakpoint = false;
    }

    /** 完整的上下文组装结果 */
    @Data
    @Builder
    public static class ContextResult {
        private List<ContextMessage> messages;
        private int totalTokens;
        private int maxTokens;
        private boolean compressed;
        private String compressionSummary;
        /** 稳定缓存键：同一用户+模型+系统提示共享，用于 provider 的 prompt_cache_key */
        private String cacheKey;
    }

    /**
     * 构建对话上下文
     */
    public ContextResult buildContext(String systemPrompt,
                                      String sessionId,
                                      String userId,
                                      List<ContextMessage> history,
                                      String currentMessage,
                                      String modelName) {

        int maxTokens = ContextWindowConfig.getMaxWindow(modelName);
        int bufferTokens = contextConfig.getBufferTokens();
        int effectiveMaxTokens = maxTokens - bufferTokens;

        List<ContextMessage> allMessages = new ArrayList<>();

        // 1. 系统提示词 (最高优先级)
        if (systemPrompt != null && !systemPrompt.isBlank()) {
            allMessages.add(ContextMessage.builder()
                    .role("system")
                    .content(systemPrompt)
                    .priority(100)
                    .source("system_prompt")
                    .cacheBreakpoint(true)
                    .build());
        }

        // 2. 加载长期记忆。短期会话历史已通过 history 参数加入，不能重复注入。
        List<MemoryEntry> memories = memoryManager.loadLongTermMemories(
                userId, effectiveMaxTokens / 4);
        String memoryContext = memoryManager.formatAsContext(memories);
        if (!memoryContext.isBlank()) {
            allMessages.add(ContextMessage.builder()
                    .role("system")
                    .content(memoryContext)
                    .priority(80)
                    .source("memory")
                    .cacheBreakpoint(true)
                    .build());
        }

        // 3. 历史滚动摘要（来自上一次压缩，稳定块的一部分，位于 memory 之后）
        String priorSummary = sessionContextStore.getSummary(sessionId).orElse(null);
        if (priorSummary != null && !priorSummary.isBlank()) {
            allMessages.add(ContextMessage.builder()
                    .role("system")
                    .content("对话历史摘要: " + priorSummary)
                    .priority(70)
                    .source("compression")
                    .build());
        }

        // 4. 历史对话 (中优先级)
        if (history != null) {
            allMessages.addAll(history);
        }

        // 5. 当前消息 (高优先级)
        allMessages.add(ContextMessage.builder()
                .role("user")
                .content(currentMessage)
                .priority(90)
                .source("latest")
                .build());

        // 计算Token总量
        int totalTokens = tokenCounter.countMessages(allMessages);
        boolean compressed = false;
        String compressionSummary = null;

        // 检查是否需要优化
        double usageRatio = (double) totalTokens / effectiveMaxTokens;
        log.debug("Context token usage: {}/{} ({:.1%}), strategies: {}",
                totalTokens, effectiveMaxTokens, usageRatio, contextConfig.getStrategies());

        if (usageRatio >= contextConfig.getCompressionThreshold()) {
            // 触发上下文优化
            allMessages = optimizeContext(allMessages, effectiveMaxTokens);
            // 如果仍然超限，触发压缩
            totalTokens = tokenCounter.countMessages(allMessages);
            if ((double) totalTokens / effectiveMaxTokens >= contextConfig.getCompressionThreshold()) {
                compressionSummary = compressHistory(allMessages);
                if (compressionSummary != null && !compressionSummary.isBlank()) {
                    compressed = true;
                    // 用压缩摘要替代部分历史消息
                    allMessages = replaceWithCompression(allMessages, compressionSummary, effectiveMaxTokens);
                    // 持久化滚动摘要，下一轮直接复用，避免重复压缩
                    sessionContextStore.setSummary(sessionId, compressionSummary);
                }
            }
        }

        totalTokens = tokenCounter.countMessages(allMessages);
        log.info("Context built: session={}, messages={}, tokens={}/{}, compressed={}, cache={}",
                sessionId, allMessages.size(), totalTokens, maxTokens, compressed,
                contextConfig.isPromptCacheEnabled() ? "enabled" : "disabled");

        return ContextResult.builder()
                .messages(allMessages)
                .totalTokens(totalTokens)
                .maxTokens(maxTokens)
                .compressed(compressed)
                .compressionSummary(compressionSummary)
                .cacheKey(contextConfig.isPromptCacheEnabled()
                        ? buildCacheKey(userId, modelName, systemPrompt)
                        : null)
                .build();
    }

    /**
     * 优化上下文 — 按“最小高信号 token 集合”原则裁剪。
     *
     * 与旧实现不同，这里不再按 role 重排（那会破坏 user/assistant 交替顺序，
     * 也会让稳定前缀失效）。保留策略：
     * 1. 系统提示词与最新消息必须保留；
     * 2. 记忆块与滚动摘要整体保留（放不下才整体放弃）；
     * 3. 历史从最新往旧保留，优先最近的轮次；
     * 4. 整条内容完全相同的消息去重；
     * 5. 输出顺序与原始顺序一致。
     */
    private List<ContextMessage> optimizeContext(List<ContextMessage> messages, int maxTokens) {
        Set<ContextMessage> retained = Collections.newSetFromMap(new IdentityHashMap<>());
        Set<String> seenContents = new HashSet<>();
        int budget = maxTokens;

        // 1. 必留：系统提示词与最新消息
        for (ContextMessage msg : messages) {
            if ("system_prompt".equals(msg.getSource()) || "latest".equals(msg.getSource())) {
                int msgTokens = messageTokens(msg);
                if (!seenContents.add(contentHash(msg))) {
                    continue;
                }
                if (budget >= msgTokens) {
                    retained.add(msg);
                    budget -= msgTokens;
                }
            }
        }

        // 2. 记忆块与滚动摘要：整体保留，放不下则整体放弃
        for (ContextMessage msg : messages) {
            if ("memory".equals(msg.getSource()) || "compression".equals(msg.getSource())) {
                int msgTokens = messageTokens(msg);
                if (retained.contains(msg) || !seenContents.add(contentHash(msg))) {
                    continue;
                }
                if (budget >= msgTokens) {
                    retained.add(msg);
                    budget -= msgTokens;
                }
            }
        }

        // 3. 历史：从最新往旧保留，直到预算耗尽
        for (int i = messages.size() - 1; i >= 0; i--) {
            ContextMessage msg = messages.get(i);
            if (!"history".equals(msg.getSource())) {
                continue;
            }
            int msgTokens = messageTokens(msg);
            if (!seenContents.add(contentHash(msg))) {
                continue;
            }
            if (budget < msgTokens) {
                break;
            }
            retained.add(msg);
            budget -= msgTokens;
        }

        // 4. 按原始顺序输出
        List<ContextMessage> optimized = new ArrayList<>();
        for (ContextMessage msg : messages) {
            if (retained.contains(msg)) {
                optimized.add(msg);
            }
        }

        int removed = messages.size() - optimized.size();
        if (removed > 0) {
            log.info("Context optimized: removed {} messages (budget={})", removed, maxTokens);
        }

        return optimized;
    }

    /**
     * 压缩历史对话（只压缩 history 与旧滚动摘要，不压缩系统提示和长期记忆，
     * 保证 system/memory 前缀保持稳定）
     */
    private String compressHistory(List<ContextMessage> messages) {
        List<ContextMessage> historyToCompress = messages.stream()
                .filter(m -> "history".equals(m.getSource()) || "compression".equals(m.getSource()))
                .collect(Collectors.toList());

        if (historyToCompress.isEmpty()) {
            return null;
        }

        return compressor.compress(historyToCompress);
    }

    /**
     * 用压缩摘要替换历史消息
     */
    private List<ContextMessage> replaceWithCompression(List<ContextMessage> messages,
                                                         String summary,
                                                         int maxTokens) {
        List<ContextMessage> result = new ArrayList<>();
        int budget = maxTokens;

        // 1. 系统消息（system_prompt / memory）原样保留
        for (ContextMessage msg : messages) {
            if ("system_prompt".equals(msg.getSource()) || "memory".equals(msg.getSource())) {
                int msgTokens = messageTokens(msg);
                if (budget >= msgTokens) {
                    result.add(msg);
                    budget -= msgTokens;
                }
            }
        }

        // 2. 新的压缩摘要（替代 history 与旧摘要）
        if (summary != null && !summary.isBlank()) {
            ContextMessage summaryMsg = ContextMessage.builder()
                    .role("system")
                    .content("对话历史摘要: " + summary)
                    .priority(70)
                    .source("compression")
                    .build();
            int msgTokens = messageTokens(summaryMsg);
            if (budget >= msgTokens) {
                result.add(summaryMsg);
                budget -= msgTokens;
            }
        }

        // 3. 最近的历史消息（压缩后保留最后几轮，保证最近对话连续性）
        List<ContextMessage> history = messages.stream()
                .filter(m -> "history".equals(m.getSource()))
                .collect(Collectors.toList());
        for (int i = Math.max(0, history.size() - 4); i < history.size(); i++) {
            ContextMessage msg = history.get(i);
            int msgTokens = messageTokens(msg);
            if (budget < msgTokens) {
                break;
            }
            result.add(msg);
            budget -= msgTokens;
        }

        // 4. 最新消息
        for (ContextMessage msg : messages) {
            if ("latest".equals(msg.getSource())) {
                int msgTokens = messageTokens(msg);
                if (budget >= msgTokens) {
                    result.add(msg);
                    budget -= msgTokens;
                }
            }
        }

        return result;
    }

    /**
     * 获取上下文窗口的Token使用率
     */
    public double getUsageRatio(int usedTokens, String modelName) {
        int maxTokens = ContextWindowConfig.getMaxWindow(modelName);
        return (double) usedTokens / maxTokens;
    }

    private int messageTokens(ContextMessage message) {
        return tokenCounter.count(message.getContent()) + 4;
    }

    private String contentHash(ContextMessage message) {
        return Integer.toHexString((message.getRole() + "\u0000" + message.getContent()).hashCode());
    }

    /**
     * 缓存键：同一用户 + 模型 + 系统提示版本共享。
     * 不含 sessionId：跨会话复用相同前缀时也能命中同一路由。
     */
    private String buildCacheKey(String userId, String modelName, String systemPrompt) {
        String safeUser = userId == null ? "default" : userId;
        String safeModel = modelName == null ? "default" : modelName;
        String promptHash = systemPrompt == null ? "" : Integer.toHexString(systemPrompt.hashCode());
        return "chat:" + safeUser + ":" + safeModel + ":" + promptHash;
    }
}
