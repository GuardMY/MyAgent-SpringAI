package com.myagent.plugin.rag;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RagEvaluatorTest {

    @Test
    void reportsHitRateAndCoverageBasedOnRetrievedContent() {
        RagService ragService = mock(RagService.class);
        when(ragService.searchByKb(1L, "年假怎么休", 5)).thenReturn(
                List.of(new VectorStore.SearchResult("chunk-1", 0.9,
                        Map.of("content", "员工累计工作满1年不满10年的，年假5天。"))));
        when(ragService.searchByKb(2L, "报销流程", 5)).thenReturn(
                List.of(new VectorStore.SearchResult("chunk-2", 0.8,
                        Map.of("content", "报销需附发票。"))));

        RagEvaluator evaluator = new RagEvaluator(ragService, new ObjectMapper());

        // 使用内联评测集：两条用例，第一条期望短语都命中，第二条命中报销但缺“电子发票”。
        RagEvaluator.EvalReport report = evaluator.evaluateInline(List.of(
                new RagEvaluator.EvalCase("年假怎么休", 1L, "semantic", null,
                        List.of("年假", "5天")),
                new RagEvaluator.EvalCase("报销流程", 2L, "semantic", null,
                        List.of("报销", "电子发票"))), 5);

        assertThat(report.totalCases()).isEqualTo(2);
        assertThat(report.hitCases()).isEqualTo(1);
        assertThat(report.hitRate()).isEqualTo(0.5);
        assertThat(report.avgCoverage()).isEqualTo(0.75);
    }

    @Test
    void evaluateRunsAgainstBundledEvalSetWithoutThrowing() {
        RagService ragService = mock(RagService.class);
        RagEvaluator evaluator = new RagEvaluator(ragService, new ObjectMapper());

        RagEvaluator.EvalReport report = evaluator.evaluate(5);

        assertThat(report).isNotNull();
        assertThat(report.totalCases()).isEqualTo(3);
    }
}
