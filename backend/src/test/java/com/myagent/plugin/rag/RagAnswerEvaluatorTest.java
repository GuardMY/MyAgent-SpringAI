package com.myagent.plugin.rag;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.myagent.core.llm.BaseLlmClient;
import com.myagent.core.llm.LlmClientFactory;
import com.myagent.core.llm.LlmResponse;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RagAnswerEvaluatorTest {

    @Test
    void parsesFaithfulnessAndRelevanceFromLlmJson() {
        LlmClientFactory factory = mock(LlmClientFactory.class);
        BaseLlmClient client = mock(BaseLlmClient.class);
        when(factory.getDefaultClient()).thenReturn(client);
        when(client.getModelName()).thenReturn("test-model");
        when(client.chatSync(any())).thenReturn(LlmResponse.builder()
                .success(true)
                .content("{\"faithfulness\":0.85,\"answer_relevance\":0.9,\"reason\":\"基本忠实且直接作答\"}")
                .build());
        RagAnswerEvaluator evaluator = new RagAnswerEvaluator(factory, new ObjectMapper());

        RagAnswerEvaluator.AnswerScore score = evaluator.evaluate(
                "年假怎么休", "满1年休5天。", List.of("员工满1年休5天。"));

        assertThat(score.faithfulness()).isEqualTo(0.85);
        assertThat(score.answerRelevance()).isEqualTo(0.9);
        assertThat(score.reason()).contains("忠实");
    }

    @Test
    void returnsNegativeScoresWhenEvaluationCallFails() {
        LlmClientFactory factory = mock(LlmClientFactory.class);
        BaseLlmClient client = mock(BaseLlmClient.class);
        when(factory.getDefaultClient()).thenReturn(client);
        when(client.getModelName()).thenReturn("test-model");
        when(client.chatSync(any())).thenReturn(LlmResponse.error("unavailable"));
        RagAnswerEvaluator evaluator = new RagAnswerEvaluator(factory, new ObjectMapper());

        RagAnswerEvaluator.AnswerScore score = evaluator.evaluate("q", "a", List.of("chunk"));

        assertThat(score.faithfulness()).isNegative();
        assertThat(score.answerRelevance()).isNegative();
    }
}
