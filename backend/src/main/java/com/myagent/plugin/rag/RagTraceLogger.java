package com.myagent.plugin.rag;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * RAG 完整溯源埋点。
 *
 * 以单行 JSON 输出 query、检索模式、过滤条件、chunk_id、检索/重排分数与
 * 来源文档，出问题时可以定位是召回错了还是排序错了，而不是黑盒调试。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RagTraceLogger {

    private final ObjectMapper objectMapper;

    public void trace(TraceEvent event) {
        try {
            log.info("RAG_TRACE {}", objectMapper.writeValueAsString(event));
        } catch (JsonProcessingException e) {
            log.warn("RAG_TRACE serialization failed: {}", e.getMessage());
        }
    }

    public record TraceEvent(
            String query,
            String mode,
            Long kbId,
            Map<String, String> filter,
            int topK,
            String reranker,
            long latencyMs,
            List<Hit> hits
    ) {}

    public record Hit(
            String chunkId,
            String docId,
            String docTitle,
            double score
    ) {}
}
