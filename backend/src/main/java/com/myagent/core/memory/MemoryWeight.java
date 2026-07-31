package com.myagent.core.memory;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;

/**
 * 记忆权重打分器
 * 基于访问频率、重要度、时间衰减计算记忆权重
 */
@Slf4j
@Component
public class MemoryWeight {

    /** 时间衰减因子 (天) */
    private static final double DECAY_FACTOR = 30.0;

    /** 访问频率系数 */
    private static final double FREQUENCY_COEFFICIENT = 0.3;

    /** 重要度基础分 */
    private static final double BASE_SCORE = 0.2;

    /**
     * 计算记忆权重
     * @param entry 记忆条目
     * @return 权重分数 [0, 1]
     */
    public double calculate(MemoryEntry entry) {
        double score = BASE_SCORE;

        // 1. 访问频率加分
        score += Math.min(entry.getAccessCount() * FREQUENCY_COEFFICIENT, 0.3);

        // 2. 时间衰减
        double decayRate = calculateDecayRate(entry.getCreateTime());
        score *= Math.max(decayRate, 0.1);

        // 3. 最近访问加分
        double recentBonus = calculateRecentBonus(entry.getLastAccessTime());
        score += recentBonus;

        // 4. 内容重要度加分 (基于内容长度和角色)
        if (entry.getContent() != null) {
            if (entry.getContent().length() > 200) {
                score += 0.05; // 长内容可能包含更多信息
            }
            if ("system".equals(entry.getRole())) {
                score += 0.1; // 系统消息权重更高
            }
        }

        return Math.min(Math.max(score, 0.0), 1.0);
    }

    /**
     * 时间衰减率 (指数衰减)
     */
    private double calculateDecayRate(LocalDateTime createTime) {
        long days = Duration.between(createTime, LocalDateTime.now()).toDays();
        return Math.exp(-days / DECAY_FACTOR);
    }

    /**
     * 最近访问加分
     */
    private double calculateRecentBonus(LocalDateTime lastAccess) {
        long hoursSinceAccess = Duration.between(lastAccess, LocalDateTime.now()).toHours();
        if (hoursSinceAccess < 1) return 0.15;
        if (hoursSinceAccess < 24) return 0.1;
        if (hoursSinceAccess < 72) return 0.05;
        return 0.01;
    }

    /**
     * 判断记忆是否应该被遗忘
     * @param entry 记忆条目
     * @param threshold 遗忘阈值
     * @return true 应该被遗忘
     */
    public boolean shouldForget(MemoryEntry entry, double threshold) {
        double weight = calculate(entry);
        return weight < threshold;
    }

    /**
     * 判断记忆是否应该沉淀到长期记忆
     */
    public boolean shouldPersistToLongTerm(MemoryEntry entry) {
        return entry.getAccessCount() >= 3
                && calculate(entry) > 0.5
                && entry.getContent() != null
                && entry.getContent().length() > 50;
    }
}
