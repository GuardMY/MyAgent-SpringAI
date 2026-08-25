package com.myagent.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.myagent.dao.entity.RagFeedback;
import com.myagent.dao.mapper.RagFeedbackMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class RagFeedbackServiceTest {

    @Test
    void persistsFeedbackWithChunkIdsAsJson() {
        RagFeedbackMapper mapper = mock(RagFeedbackMapper.class);
        RagFeedbackService service = new RagFeedbackService(mapper, new ObjectMapper());

        service.save("session-1", "年假怎么休", false, "回答过时",
                List.of("doc-1-chunk-0", "doc-1-chunk-1"));

        ArgumentCaptor<RagFeedback> captor = ArgumentCaptor.forClass(RagFeedback.class);
        verify(mapper).insert(captor.capture());
        RagFeedback saved = captor.getValue();
        assertThat(saved.getSessionId()).isEqualTo("session-1");
        assertThat(saved.getUseful()).isFalse();
        assertThat(saved.getChunkIds()).contains("doc-1-chunk-0");
    }
}
