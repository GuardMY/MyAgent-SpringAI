package com.myagent.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.myagent.dao.entity.RagFeedback;
import com.myagent.dao.mapper.RagFeedbackMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * RAG 反馈收集 — 用户“有用/没用”与补充说明落库，供 badcase 复盘。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RagFeedbackService {

    private final RagFeedbackMapper feedbackMapper;
    private final ObjectMapper objectMapper;

    @Transactional
    public RagFeedback save(String sessionId, String query, Boolean useful, String comment,
                            List<String> chunkIds) {
        RagFeedback feedback = new RagFeedback();
        feedback.setSessionId(sessionId);
        feedback.setQuery(query);
        feedback.setUseful(useful);
        feedback.setComment(comment);
        feedback.setChunkIds(toJson(chunkIds));
        feedbackMapper.insert(feedback);
        log.info("RagFeedback saved: useful={}, query='{}', chunkIds={}",
                useful, query, chunkIds);
        return feedback;
    }

    private String toJson(List<String> chunkIds) {
        if (chunkIds == null || chunkIds.isEmpty()) {
            return "[]";
        }
        try {
            return objectMapper.writeValueAsString(chunkIds);
        } catch (JsonProcessingException e) {
            log.warn("RagFeedback: chunkIds serialization failed: {}", e.getMessage());
            return "[]";
        }
    }
}
