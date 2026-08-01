package com.myagent.plugin.tool;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 工具调用日志与限流器 — 预留扩展
 *
 * 功能：
 * - 记录每次工具调用的参数、结果、耗时
 * - 限流控制 (每工具可配置QPS上限)
 * - 调用统计 (成功/失败次数、平均耗时)
 */
@Slf4j
@Component
public class ToolInvocationLogger {

    /** 每个工具的最大QPS (默认) */
    private static final int DEFAULT_MAX_QPS = 100;

    /** 滑动窗口大小(ms) */
    private static final long WINDOW_SIZE_MS = 1000;

    /** 每个工具的调用计数 */
    private final Map<String, AtomicLong> invocationCounts = new ConcurrentHashMap<>();

    /** 每个工具的窗口起始时间 */
    private final Map<String, Long> windowStartTimes = new ConcurrentHashMap<>();

    /** 每个工具的调用统计 */
    private final Map<String, ToolStats> statsMap = new ConcurrentHashMap<>();

    /**
     * 检查是否允许调用 (限流检查)
     * @return true 允许调用
     */
    public boolean tryAcquire(String toolName) {
        long now = System.currentTimeMillis();
        windowStartTimes.putIfAbsent(toolName, now);
        long windowStart = windowStartTimes.get(toolName);

        // 如果过了窗口期，重置
        if (now - windowStart > WINDOW_SIZE_MS) {
            windowStartTimes.put(toolName, now);
            invocationCounts.put(toolName, new AtomicLong(0));
        }

        AtomicLong count = invocationCounts.computeIfAbsent(toolName, k -> new AtomicLong(0));
        return count.incrementAndGet() <= DEFAULT_MAX_QPS;
    }

    /**
     * 记录一次成功的工具调用
     */
    public void recordSuccess(String toolName, Map<String, Object> params, String result, long durationMs) {
        ToolStats stats = statsMap.computeIfAbsent(toolName, k -> new ToolStats());
        stats.successCount.incrementAndGet();
        stats.totalDurationMs.addAndGet(durationMs);
        stats.lastInvocationTime = Instant.now();

        log.info("Tool [{}] executed successfully: duration={}ms, params={}",
                toolName, durationMs, truncate(String.valueOf(params), 200));
    }

    /**
     * 记录一次失败的工具调用
     */
    public void recordFailure(String toolName, Map<String, Object> params, String error, long durationMs) {
        ToolStats stats = statsMap.computeIfAbsent(toolName, k -> new ToolStats());
        stats.failureCount.incrementAndGet();
        stats.lastInvocationTime = Instant.now();

        log.error("Tool [{}] execution failed: error={}, duration={}ms", toolName, error, durationMs);
    }

    /**
     * 获取工具调用统计
     */
    public Map<String, Object> getToolStats(String toolName) {
        ToolStats stats = statsMap.get(toolName);
        if (stats == null) {
            return Map.of();
        }
        long total = stats.successCount.get() + stats.failureCount.get();
        return Map.of(
                "tool", toolName,
                "total_invocations", total,
                "success_count", stats.successCount.get(),
                "failure_count", stats.failureCount.get(),
                "success_rate", total > 0 ? String.format("%.2f%%",
                        100.0 * stats.successCount.get() / total) : "N/A",
                "avg_duration_ms", total > 0 ? stats.totalDurationMs.get() / total : 0,
                "last_invocation", stats.lastInvocationTime != null
                        ? stats.lastInvocationTime.toString() : "N/A"
        );
    }

    private String truncate(String s, int maxLen) {
        return s.length() > maxLen ? s.substring(0, maxLen) + "..." : s;
    }

    private static class ToolStats {
        final AtomicLong successCount = new AtomicLong(0);
        final AtomicLong failureCount = new AtomicLong(0);
        final AtomicLong totalDurationMs = new AtomicLong(0);
        volatile Instant lastInvocationTime;
    }
}
