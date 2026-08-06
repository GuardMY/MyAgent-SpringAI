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

    /** 上下文消息的结构 */
    @Data
    @Builder
    public static class ContextMessage {
        private String role;
        private String content;
        private int priority;     // 越高越重要
        private String source;    // system_prompt / memory / history / latest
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
                    .build());
        }

        // 3. 历史对话 (中优先级)
        if (history != null) {
            allMessages.addAll(history);
        }

        // 4. 当前消息 (高优先级)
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
                compressed = true;
                // 用压缩摘要替代部分历史消息
                allMessages = replaceWithCompression(allMessages, compressionSummary, effectiveMaxTokens);
            }
        }

        totalTokens = tokenCounter.countMessages(allMessages);
        log.info("Context built: messages={}, tokens={}/{}, compressed={}",
                allMessages.size(), totalTokens, maxTokens, compressed);

        return ContextResult.builder()
                .messages(allMessages)
                .totalTokens(totalTokens)
                .maxTokens(maxTokens)
                .compressed(compressed)
                .compressionSummary(compressionSummary)
                .build();
    }

    /**
     * 优化上下文 — 按策略裁剪
     */
    private List<ContextMessage> optimizeContext(List<ContextMessage> messages, int maxTokens) {
        // 策略1: 保留系统提示词
        // 策略2: 保留最新消息
        // 策略3: 保留高权重记忆
        // 策略4: 移除低权重历史
        // 策略5: 去重

        // 按优先级排序
        List<ContextMessage> sorted = new ArrayList<>(messages);
        sorted.sort(Comparator.comparingInt(ContextMessage::getPriority).reversed());

        // 按优先级依次选取，直到Token限制
        List<ContextMessage> optimized = new ArrayList<>();
        int tokenSum = 0;
        Set<String> seen = new HashSet<>();

        for (ContextMessage msg : sorted) {
            int msgTokens = tokenCounter.count(msg.getContent()) + 4;

            // 去重检查
            String contentHash = Integer.toHexString(msg.getContent().hashCode());
            if (seen.contains(contentHash)) {
                continue; // 策略5: 去重
            }
            seen.add(contentHash);

            if (tokenSum + msgTokens > maxTokens) {
                break;
            }

            optimized.add(msg);
            tokenSum += msgTokens;
        }

        // 按原始顺序恢复 (系统消息在前，用户和助手交替)
        optimized.sort(Comparator.comparingInt(m -> {
            return switch (m.getRole()) {
                case "system" -> 0;
                case "user" -> 1;
                case "assistant" -> 2;
                default -> 3;
            };
        }));

        int removed = messages.size() - optimized.size();
        if (removed > 0) {
            log.info("Context optimized: removed {} low-priority messages", removed);
        }

        return optimized;
    }

    /**
     * 压缩历史对话
     */
    private String compressHistory(List<ContextMessage> messages) {
        // 只压缩中间的历史对话，不压缩系统提示和最新消息
        List<ContextMessage> historyToCompress = messages.stream()
                .filter(m -> !"system".equals(m.getRole()) && !"latest".equals(m.getSource()))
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

        // 保留系统消息
        messages.stream()
                .filter(m -> "system".equals(m.getRole()))
                .forEach(result::add);

        // 插入压缩摘要
        if (summary != null && !summary.isBlank()) {
            result.add(ContextMessage.builder()
                    .role("system")
                    .content("对话历史摘要: " + summary)
                    .priority(70)
                    .source("compression")
                    .build());
        }

        // 保留最新消息
        messages.stream()
                .filter(m -> "latest".equals(m.getSource()))
                .forEach(result::add);

        return result;
    }

    /**
     * 获取上下文窗口的Token使用率
     */
    public double getUsageRatio(int usedTokens, String modelName) {
        int maxTokens = ContextWindowConfig.getMaxWindow(modelName);
        return (double) usedTokens / maxTokens;
    }
}
