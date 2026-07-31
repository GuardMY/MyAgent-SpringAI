package com.myagent.core.intent.impl;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.myagent.config.IntentConfig;
import com.myagent.core.intent.IntentRecognizer;
import com.myagent.core.intent.IntentResult;
import com.myagent.core.intent.IntentType;
import com.myagent.dao.entity.IntentRecord;
import com.myagent.dao.mapper.IntentRecordMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.regex.Pattern;

/**
 * 规则意图识别器 — 关键词/正则快速匹配
 * 用于处理高频简单意图，无需调用LLM，响应快
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RuleIntentRecognizer implements IntentRecognizer {

    private final IntentRecordMapper intentRecordMapper;
    private final IntentConfig intentConfig;
    private final ObjectMapper objectMapper = new ObjectMapper();

    /** 缓存编译后的正则表达式 */
    private final Map<String, List<Pattern>> patternCache = new HashMap<>();

    /** 缓存关键词映射 */
    private final Map<IntentType, List<String>> keywordCache = new EnumMap<>(IntentType.class);

    @Override
    public IntentResult recognize(String userInput, String context) {
        if (userInput == null || userInput.isBlank()) {
            return IntentResult.defaultChat(userInput);
        }

        String input = userInput.toLowerCase().trim();
        refreshCacheIfNeeded();

        // 按优先级匹配关键词
        List<IntentRecord> configs = intentRecordMapper.findAllEnabled();
        for (IntentRecord config : configs) {
            if (config.getRequiresLlm() == 1) continue; // 跳过需要LLM的意图

            double score = matchScore(input, config);
            if (score >= intentConfig.getRulePriorityThreshold()) {
                IntentType type;
                try {
                    type = IntentType.valueOf(config.getIntentType());
                } catch (IllegalArgumentException e) {
                    continue;
                }

                log.debug("Rule matched: type={}, score={}, input={}",
                        config.getIntentType(), score, userInput.substring(0, Math.min(30, userInput.length())));

                return IntentResult.builder()
                        .intentType(type)
                        .confidence(score)
                        .needPlan(type.isNeedPlan())
                        .needTool(type.isNeedTool())
                        .source("rule")
                        .originalInput(userInput)
                        .build();
            }
        }

        // 无规则匹配，返回低置信度CHAT，交给LLM识别
        return IntentResult.builder()
                .intentType(IntentType.CHAT)
                .confidence(0.3)
                .needPlan(false)
                .needTool(false)
                .source("rule_fallback")
                .originalInput(userInput)
                .build();
    }

    @Override
    public String getName() {
        return "RuleIntentRecognizer";
    }

    @Override
    public int getPriority() {
        return 10; // 高优先级，先于LLM
    }

    /**
     * 计算匹配分数
     */
    private double matchScore(String input, IntentRecord config) {
        double score = 0.0;

        // 1. 关键词匹配
        List<String> keywords = parseJsonArray(config.getKeywords());
        for (String keyword : keywords) {
            if (input.contains(keyword.toLowerCase())) {
                score += 0.3;
            }
        }

        // 2. 正则匹配
        List<String> patterns = parseJsonArray(config.getPatterns());
        for (String patternStr : patterns) {
            try {
                if (Pattern.compile(patternStr, Pattern.CASE_INSENSITIVE).matcher(input).find()) {
                    score += 0.4;
                }
            } catch (Exception e) {
                log.warn("Invalid regex pattern: {}", patternStr);
            }
        }

        // 3. 优先级加成
        score += config.getPriority() * 0.05;

        return Math.min(score, 1.0);
    }

    @SuppressWarnings("unchecked")
    private List<String> parseJsonArray(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<List<String>>() {});
        } catch (Exception e) {
            return List.of();
        }
    }

    private void refreshCacheIfNeeded() {
        // 简单实现：每次识别前不刷新缓存，由定时任务或配置变更触发
        // 生产环境建议使用Caffeine缓存 + 定时刷新
    }
}
