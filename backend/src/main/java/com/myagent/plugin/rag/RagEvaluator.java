package com.myagent.plugin.rag;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 轻量评测闭环：基于业务评测集自动评估召回质量。
 *
 * 评测集位于 classpath:rag-eval/eval-set.json，每条用例包含真实业务 query、
 * 期望命中的关键短语；评估器执行检索后计算：
 * - hitRate：短语全部命中的用例占比
 * - avgCoverage：平均短语覆盖度
 *
 * 自动化指标仅作参考，仍须配合人工评审与 badcase 飞轮（文档：评测与持续迭代闭环）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RagEvaluator {

    private static final String EVAL_SET_RESOURCE = "rag-eval/eval-set.json";

    private final RagService ragService;
    private final ObjectMapper objectMapper;

    public EvalReport evaluate(int topK) {
        List<EvalCase> cases = loadCases();
        if (cases.isEmpty()) {
            log.warn("RagEvaluator: eval set '{}' is missing or empty", EVAL_SET_RESOURCE);
            return EvalReport.empty();
        }
        return evaluateCases(cases, topK);
    }

    /** 测试用：直接对传入的用例集执行评测。 */
    EvalReport evaluateInline(List<EvalCase> cases, int topK) {
        return evaluateCases(cases, topK);
    }

    private EvalReport evaluateCases(List<EvalCase> cases, int topK) {
        List<EvalResult> results = new ArrayList<>();
        for (EvalCase evalCase : cases) {
            results.add(evaluateCase(evalCase, topK));
        }

        long hitCount = results.stream().filter(EvalResult::hit).count();
        double avgCoverage = results.isEmpty() ? 0.0
                : results.stream().mapToDouble(EvalResult::coverage).average().orElse(0.0);
        return new EvalReport(results.size(), hitCount,
                results.isEmpty() ? 0.0 : (double) hitCount / results.size(),
                avgCoverage, results);
    }

    private EvalResult evaluateCase(EvalCase evalCase, int topK) {
        List<VectorStore.SearchResult> retrieved;
        try {
            if ("hybrid".equals(evalCase.mode())) {
                retrieved = ragService.hybridSearch(evalCase.kbId(), evalCase.query(),
                        evalCase.keyword() == null ? evalCase.query() : evalCase.keyword(), topK);
            } else if (evalCase.kbId() != null) {
                retrieved = ragService.searchByKb(evalCase.kbId(), evalCase.query(), topK);
            } else {
                retrieved = ragService.search(evalCase.query(), topK);
            }
        } catch (Exception e) {
            log.error("RagEvaluator: evaluation failed for query '{}': {}",
                    evalCase.query(), e.getMessage());
            return EvalResult.failure(evalCase, List.of());
        }

        List<String> retrievedTexts = retrieved.stream()
                .map(result -> result.metadata() == null
                        ? "" : result.metadata().getOrDefault("content", ""))
                .toList();
        List<String> matched = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        for (String phrase : evalCase.expectedPhrases()) {
            if (retrievedTexts.stream().anyMatch(text -> text.contains(phrase))) {
                matched.add(phrase);
            } else {
                missing.add(phrase);
            }
        }
        List<String> chunkIds = retrieved.stream().map(VectorStore.SearchResult::id).toList();
        return new EvalResult(evalCase.query(), evalCase.kbId(), missing.isEmpty(),
                matched, missing, chunkIds);
    }

    private List<EvalCase> loadCases() {
        try (InputStream input = new ClassPathResource(EVAL_SET_RESOURCE).getInputStream()) {
            return objectMapper.readValue(input, new TypeReference<List<EvalCase>>() {});
        } catch (IOException e) {
            log.warn("RagEvaluator: cannot load eval set '{}': {}", EVAL_SET_RESOURCE, e.getMessage());
            return List.of();
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record EvalCase(
            String query,
            Long kbId,
            String mode,
            String keyword,
            List<String> expectedPhrases
    ) {}

    public record EvalResult(
            String query,
            Long kbId,
            boolean hit,
            List<String> matchedPhrases,
            List<String> missingPhrases,
            List<String> topChunkIds
    ) {
        double coverage() {
            int total = matchedPhrases.size() + missingPhrases.size();
            return total == 0 ? 0.0 : (double) matchedPhrases.size() / total;
        }

        static EvalResult failure(EvalCase evalCase, List<String> chunkIds) {
            return new EvalResult(evalCase.query(), evalCase.kbId(), false,
                    List.of(), List.of("检索异常"), chunkIds);
        }
    }

    public record EvalReport(
            int totalCases,
            long hitCases,
            double hitRate,
            double avgCoverage,
            List<EvalResult> results
    ) {
        static EvalReport empty() {
            return new EvalReport(0, 0, 0.0, 0.0, List.of());
        }

        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("totalCases", totalCases);
            map.put("hitCases", hitCases);
            map.put("hitRate", hitRate);
            map.put("avgCoverage", avgCoverage);
            List<Map<String, Object>> caseResults = new ArrayList<>();
            for (EvalResult result : results) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("query", result.query());
                item.put("kbId", result.kbId());
                item.put("hit", result.hit());
                item.put("matchedPhrases", result.matchedPhrases());
                item.put("missingPhrases", result.missingPhrases());
                item.put("topChunkIds", result.topChunkIds());
                caseResults.add(item);
            }
            map.put("results", caseResults);
            return map;
        }
    }
}
