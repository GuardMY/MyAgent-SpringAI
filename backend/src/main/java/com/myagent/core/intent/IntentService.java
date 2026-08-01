package com.myagent.core.intent;

import com.myagent.config.IntentConfig;
import com.myagent.core.intent.impl.LlmIntentRecognizer;
import com.myagent.core.intent.impl.RuleIntentRecognizer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 意图识别服务 — 双层识别机制统一编排
 *
 * 核心职责：
 * 1. 规则优先匹配 (高频简单意图快速识别)
 * 2. LLM语义兜底 (复杂模糊语义精准识别)
 * 3. 意图缓存管理 (减少重复LLM调用)
 * 4. 提取参数填充 (extractedParams)
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class IntentService {

    private final RuleIntentRecognizer ruleIntentRecognizer;
    private final LlmIntentRecognizer llmIntentRecognizer;
    private final IntentConfig intentConfig;

    /** 意图缓存 (跨会话共享) */
    private final Map<String, IntentResult> globalCache = new ConcurrentHashMap<>();

    /** 提取日期时间的正则 */
    private static final Pattern DATE_PATTERN = Pattern.compile(
            "(\\d{4}[-/年]\\d{1,2}[-/月]\\d{1,2}[日号]?)|(\\d{1,2}月\\d{1,2}[日号]?)");
    private static final Pattern TIME_PATTERN = Pattern.compile(
            "(\\d{1,2}:\\d{2})|([上下中]午\\d{1,2}[点时])");

    /**
     * 识别用户输入意图 (双层机制：规则优先 → LLM兜底)
     *
     * @param userInput 用户输入文本
     * @param context   对话上下文 (可选)
     * @return 意图识别结果
     */
    public IntentResult recognize(String userInput, String context) {
        // 第一层：规则匹配 (高优先级)
        IntentResult ruleResult = ruleIntentRecognizer.recognize(userInput, context);
        if (ruleResult.getConfidence() >= intentConfig.getRulePriorityThreshold()) {
            log.debug("Intent resolved by rule: type={}, confidence={}",
                    ruleResult.getIntentType(), ruleResult.getConfidence());
            return enrichWithParams(ruleResult, userInput);
        }

        // 第二层：LLM语义识别 (兜底)
        if (intentConfig.isLlmFallbackEnabled()) {
            // 检查全局缓存
            if (intentConfig.isCacheEnabled()) {
                String cacheKey = buildGlobalCacheKey(userInput);
                IntentResult cached = globalCache.get(cacheKey);
                if (cached != null) {
                    log.debug("Intent cache hit (global): {}", cacheKey);
                    return cached;
                }
            }

            IntentResult llmResult = llmIntentRecognizer.recognize(userInput, context);
            llmResult = enrichWithParams(llmResult, userInput);

            // 写入全局缓存
            if (intentConfig.isCacheEnabled() && llmResult.getConfidence() >= 0.5) {
                String cacheKey = buildGlobalCacheKey(userInput);
                globalCache.put(cacheKey, llmResult);
            }

            log.debug("Intent resolved by LLM: type={}, confidence={}",
                    llmResult.getIntentType(), llmResult.getConfidence());
            return llmResult;
        }

        return enrichWithParams(ruleResult, userInput);
    }

    /**
     * 清除意图缓存
     */
    public void clearCache() {
        globalCache.clear();
        llmIntentRecognizer.clearCache();
        log.info("Intent cache cleared (global + LLM)");
    }

    /**
     * 获取缓存统计
     */
    public Map<String, Object> getCacheStats() {
        return Map.of(
                "global_cache_size", globalCache.size(),
                "cache_enabled", intentConfig.isCacheEnabled(),
                "cache_ttl_seconds", intentConfig.getCacheTtlSeconds()
        );
    }

    /**
     * 丰富意图结果 — 填充 extractedParams
     */
    private IntentResult enrichWithParams(IntentResult result, String userInput) {
        if (result.getExtractedParams() == null) {
            result.setExtractedParams(new ConcurrentHashMap<>());
        }

        Map<String, String> params = result.getExtractedParams();

        // 提取日期
        Matcher dateMatcher = DATE_PATTERN.matcher(userInput);
        if (dateMatcher.find()) {
            params.put("date", dateMatcher.group());
        }

        // 提取时间
        Matcher timeMatcher = TIME_PATTERN.matcher(userInput);
        if (timeMatcher.find()) {
            params.put("time", timeMatcher.group());
        }

        // 根据意图类型提取特定参数
        switch (result.getIntentType()) {
            case TOOL_CALL -> {
                // 提取工具名称 (通常是动词短语)
                extractToolParams(userInput, params);
            }
            case TASK_PLAN -> {
                // 提取任务关键词
                if (userInput.contains("分析")) params.put("action", "analyze");
                if (userInput.contains("比较")) params.put("action", "compare");
                if (userInput.contains("总结")) params.put("action", "summarize");
                if (userInput.contains("规划")) params.put("action", "plan");
            }
            case KNOWLEDGE_QUERY -> {
                // 提取查询主题
                String[] prefixes = {"什么是", "如何", "怎么", "为什么", "解释", "定义"};
                for (String prefix : prefixes) {
                    int idx = userInput.indexOf(prefix);
                    if (idx >= 0) {
                        String topic = userInput.substring(idx + prefix.length()).trim();
                        if (topic.length() > 0 && topic.length() < 100) {
                            params.put("topic", topic);
                        }
                        break;
                    }
                }
            }
            case RAG_SEARCH -> {
                // 提取检索关键词
                params.put("search_query", userInput);
            }
        }

        return result;
    }

    /**
     * 提取工具调用参数 — v0.2 更新为实际工具名称
     */
    private void extractToolParams(String userInput, Map<String, String> params) {
        if (userInput.contains("计算") || userInput.contains("算") || userInput.contains("等于")) {
            params.put("tool", "code_executor");  // 用代码执行做精确计算
            String expr = userInput.replaceAll(".*?计算[:：]?\\s*", "");
            if (!expr.equals(userInput)) {
                params.put("expression", expr.trim());
            }
        }
        if (userInput.contains("搜索") || userInput.contains("查一下") || userInput.contains("查查")
                || userInput.contains("百度") || userInput.contains("谷歌")) {
            params.put("tool", "web_search");
            String query = userInput.replaceAll(".*?搜索[:：]?\\s*", "");
            if (!query.equals(userInput)) {
                params.put("query", query.trim());
            }
        }
        if (userInput.contains("翻译")) {
            params.put("tool", "http_request");  // 翻译可通过API实现
        }
        if (userInput.contains("天气")) {
            params.put("tool", "web_search");  // 天气用搜索获取最新数据
        }
        if (userInput.contains("知识库") || userInput.contains("文档") || userInput.contains("检索")) {
            params.put("tool", "kb_search");
        }
        if (userInput.contains("发邮件") || userInput.contains("发送邮件")) {
            params.put("tool", "send_email");
        }
        if (userInput.contains("发消息") || userInput.contains("通知") || userInput.contains("推送")) {
            params.put("tool", "im_message");
        }
        if (userInput.contains("生成图片") || userInput.contains("画图") || userInput.contains("画一张")) {
            params.put("tool", "image_gen");
        }
        if (userInput.contains("读文件") || userInput.contains("读取文件") || userInput.contains("查看文件")) {
            params.put("tool", "file_reader");
        }
        if (userInput.contains("查数据库") || userInput.contains("SQL") || userInput.contains("查询表")) {
            params.put("tool", "sql_query");
        }
        if (userInput.contains("代码") || userInput.contains("执行") || userInput.contains("运行")) {
            params.put("tool", "code_executor");
        }
        if (userInput.contains("API") || userInput.contains("接口") || userInput.contains("HTTP")) {
            params.put("tool", "http_request");
        }
    }

    /**
     * 构建全局缓存Key
     */
    private String buildGlobalCacheKey(String userInput) {
        return "intent:global:" + userInput.trim().toLowerCase()
                .replaceAll("\\s+", " ")
                .substring(0, Math.min(120, userInput.length()));
    }
}
