package com.myagent.core.statistics;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Token消耗统计服务
 * 记录LLM调用次数、Token消耗、成功率、响应时间等指标
 */
@Slf4j
@Service
public class TokenStatisticsService {

    /** 每个提供商的统计数据 */
    private final Map<String, ProviderStats> stats = new ConcurrentHashMap<>();

    /**
     * 记录一次LLM调用
     */
    public void record(String provider, String model, long tokens, boolean success, long durationMs) {
        record(provider, model, tokens, success, durationMs, 0);
    }

    /**
     * 记录一次LLM调用（含缓存命中统计）
     */
    public void record(String provider, String model, long tokens, boolean success, long durationMs,
                       long cachedTokens) {
        ProviderStats providerStats = stats.computeIfAbsent(provider, k -> new ProviderStats());
        providerStats.record(model, tokens, success, durationMs, cachedTokens);
    }

    /**
     * 获取指定提供商的统计数据
     */
    public Map<String, Object> getProviderStats(String provider) {
        ProviderStats ps = stats.get(provider);
        if (ps == null) {
            return Map.of();
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("provider", provider);
        result.put("total_requests", ps.totalRequests.get());
        result.put("successful_requests", ps.successfulRequests.get());
        result.put("failed_requests", ps.failedRequests.get());
        result.put("total_tokens", ps.totalTokens.get());
        result.put("total_cached_tokens", ps.totalCachedTokens.get());
        result.put("total_duration_ms", ps.totalDurationMs.get());
        result.put("avg_duration_ms", ps.getAvgDurationMs());
        result.put("success_rate", ps.getSuccessRate());
        result.put("avg_tokens_per_request", ps.getAvgTokensPerRequest());
        result.put("models", ps.getModelStats());
        result.put("last_updated", ps.lastUpdated);
        return result;
    }

    /**
     * 获取所有提供商的统计汇总
     */
    public Map<String, Object> getAllStats() {
        Map<String, Object> result = new LinkedHashMap<>();

        // 汇总
        long totalRequests = 0;
        long totalSuccess = 0;
        long totalFailed = 0;
        long totalTokens = 0;
        long totalCachedTokens = 0;
        long totalDurationMs = 0;

        for (ProviderStats ps : stats.values()) {
            totalRequests += ps.totalRequests.get();
            totalSuccess += ps.successfulRequests.get();
            totalFailed += ps.failedRequests.get();
            totalTokens += ps.totalTokens.get();
            totalCachedTokens += ps.totalCachedTokens.get();
            totalDurationMs += ps.totalDurationMs.get();
        }

        result.put("summary", Map.of(
                "total_requests", totalRequests,
                "successful_requests", totalSuccess,
                "failed_requests", totalFailed,
                "total_tokens", totalTokens,
                "total_cached_tokens", totalCachedTokens,
                "total_duration_ms", totalDurationMs,
                "overall_success_rate", totalRequests > 0
                        ? String.format("%.2f%%", 100.0 * totalSuccess / totalRequests)
                        : "N/A"
        ));

        // 每个提供商的详情
        Map<String, Object> providerDetails = new LinkedHashMap<>();
        for (String provider : stats.keySet()) {
            providerDetails.put(provider, getProviderStats(provider));
        }
        result.put("providers", providerDetails);

        return result;
    }

    /**
     * 重置所有统计
     */
    public void reset() {
        stats.clear();
        log.info("Token statistics reset");
    }

    /**
     * 单个提供商的统计数据
     */
    private static class ProviderStats {
        final AtomicLong totalRequests = new AtomicLong(0);
        final AtomicLong successfulRequests = new AtomicLong(0);
        final AtomicLong failedRequests = new AtomicLong(0);
        final AtomicLong totalTokens = new AtomicLong(0);
        final AtomicLong totalCachedTokens = new AtomicLong(0);
        final AtomicLong totalDurationMs = new AtomicLong(0);
        volatile Instant lastUpdated = Instant.now();

        /** 每个模型的token统计 */
        final Map<String, AtomicLong> modelTokens = new ConcurrentHashMap<>();

        void record(String model, long tokens, boolean success, long durationMs, long cachedTokens) {
            totalRequests.incrementAndGet();
            if (success) {
                successfulRequests.incrementAndGet();
            } else {
                failedRequests.incrementAndGet();
            }
            totalTokens.addAndGet(tokens);
            totalCachedTokens.addAndGet(cachedTokens);
            totalDurationMs.addAndGet(durationMs);

            if (model != null) {
                modelTokens.computeIfAbsent(model, k -> new AtomicLong(0))
                        .addAndGet(tokens);
            }
            lastUpdated = Instant.now();
        }

        double getSuccessRate() {
            long total = totalRequests.get();
            return total > 0 ? (double) successfulRequests.get() / total : 0.0;
        }

        long getAvgDurationMs() {
            long total = totalRequests.get();
            return total > 0 ? totalDurationMs.get() / total : 0;
        }

        long getAvgTokensPerRequest() {
            long total = totalRequests.get();
            return total > 0 ? totalTokens.get() / total : 0;
        }

        Map<String, Object> getModelStats() {
            Map<String, Object> result = new LinkedHashMap<>();
            modelTokens.forEach((model, tokens) ->
                    result.put(model, Map.of("tokens", tokens.get())));
            return result;
        }
    }
}
