package com.myagent.plugin.rag;

import com.myagent.config.RagConfig;
import com.myagent.dao.mapper.KnowledgeChunkMapper;
import com.myagent.dao.mapper.KnowledgeDocumentMapper;
import com.myagent.plugin.rag.impl.ScoreReranker;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class RagServiceFormatTest {

    private final RagService service = new RagService(
            mock(TextChunker.class), new RagConfig(),
            mock(KnowledgeDocumentMapper.class), mock(KnowledgeChunkMapper.class),
            mock(DocumentCleaner.class), List.of(), List.of(), List.of(new ScoreReranker()));

    @Test
    void formatsCitationsDedupesAndAddsAnswerConstraints() {
        List<VectorStore.SearchResult> results = List.of(
                new VectorStore.SearchResult("1", 0.9, Map.of(
                        "content", "员工满1年休5天。", "doc_title", "员工手册", "doc_id", "3")),
                new VectorStore.SearchResult("2", 0.8, Map.of(
                        "content", "员工满1年休5天。", "doc_title", "员工手册", "doc_id", "3")),
                new VectorStore.SearchResult("3", 0.7, Map.of(
                        "content", "报销需附发票。", "doc_title", "财务制度", "doc_id", "9")));

        String formatted = service.formatResults(results);

        assertThat(formatted)
                .contains("## 参考资料")
                .contains("《员工手册》")
                .contains("《财务制度》")
                .contains("【1】")
                .contains("严格仅使用上述参考资料")
                .contains("知识库未查询到相关信息")
                .contains("禁止编造");
        assertThat(formatted).doesNotContain("员工满1年休5天。\n\n> 员工满1年休5天。");
    }

    @Test
    void returnsEmptyStringForEmptyResults() {
        assertThat(service.formatResults(List.of())).isEmpty();
        assertThat(service.formatResults(null)).isEmpty();
    }
}
