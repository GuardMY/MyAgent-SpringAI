package com.myagent.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.myagent.config.RagConfig;
import com.myagent.dao.entity.KnowledgeBase;
import com.myagent.dao.entity.KnowledgeChunk;
import com.myagent.dao.entity.KnowledgeDocument;
import com.myagent.dao.mapper.KnowledgeBaseMapper;
import com.myagent.dao.mapper.KnowledgeChunkMapper;
import com.myagent.dao.mapper.KnowledgeDocumentMapper;
import com.myagent.plugin.rag.VectorStore;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Set;

/**
 * 知识库管理服务
 *
 * 负责知识库的 CRUD 操作，级联管理文档和分块。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KnowledgeBaseService {

    private static final Set<String> SUPPORTED_CHUNK_STRATEGIES = Set.of(
            "recursive", "fixed", "markdown", "sentence", "paragraph", "faq", "semantic");

    private final KnowledgeBaseMapper kbMapper;
    private final KnowledgeDocumentMapper docMapper;
    private final KnowledgeChunkMapper chunkMapper;
    private final RagConfig ragConfig;

    /**
     * 创建知识库
     */
    @Transactional
    public KnowledgeBase createKnowledgeBase(KnowledgeBase kb) {
        if (kb.getChunkSize() == null || kb.getChunkSize() <= 0) {
            kb.setChunkSize(500);
        }
        if (kb.getChunkOverlap() == null || kb.getChunkOverlap() < 0) {
            kb.setChunkOverlap(50);
        }
        if (kb.getChunkStrategy() == null || kb.getChunkStrategy().isBlank()) {
            kb.setChunkStrategy(ragConfig.getChunk().getStrategy());
        }
        validateChunkStrategy(kb.getChunkStrategy());
        if (kb.getEmbeddingModel() == null || kb.getEmbeddingModel().isBlank()) {
            kb.setEmbeddingModel(ragConfig.getEmbedding().getModel());
        }
        kb.setDocCount(0);
        kb.setChunkCount(0);
        kbMapper.insert(kb);
        log.info("KnowledgeBaseService: created kb '{}' (id={})", kb.getName(), kb.getId());
        return kb;
    }

    /**
     * 更新知识库
     */
    @Transactional
    public KnowledgeBase updateKnowledgeBase(Long kbId, KnowledgeBase update) {
        KnowledgeBase kb = kbMapper.selectById(kbId);
        if (kb == null) {
            throw new RuntimeException("知识库不存在: id=" + kbId);
        }
        if (update.getName() != null) {
            kb.setName(update.getName());
        }
        if (update.getDescription() != null) {
            kb.setDescription(update.getDescription());
        }
        if (update.getChunkSize() != null && update.getChunkSize() > 0) {
            kb.setChunkSize(update.getChunkSize());
        }
        if (update.getChunkOverlap() != null && update.getChunkOverlap() >= 0) {
            kb.setChunkOverlap(update.getChunkOverlap());
        }
        if (update.getChunkStrategy() != null && !update.getChunkStrategy().isBlank()) {
            validateChunkStrategy(update.getChunkStrategy());
            kb.setChunkStrategy(update.getChunkStrategy());
        }
        kbMapper.updateById(kb);
        log.info("KnowledgeBaseService: updated kb id={}", kbId);
        return kb;
    }

    private void validateChunkStrategy(String strategy) {
        if (!SUPPORTED_CHUNK_STRATEGIES.contains(strategy)) {
            throw new IllegalArgumentException("未知分块策略: " + strategy
                    + "，支持: " + SUPPORTED_CHUNK_STRATEGIES);
        }
    }

    /**
     * 删除知识库 (级联删除文档和分块)
     */
    @Transactional
    public void deleteKnowledgeBase(Long kbId) {
        KnowledgeBase kb = kbMapper.selectById(kbId);
        if (kb == null) {
            throw new RuntimeException("知识库不存在: id=" + kbId);
        }

        // 先删除文档 (也会级联删除分块)
        List<KnowledgeDocument> docs = docMapper.selectList(
                new LambdaQueryWrapper<KnowledgeDocument>().eq(KnowledgeDocument::getKbId, kbId));
        for (KnowledgeDocument doc : docs) {
            chunkMapper.deleteByDocId(doc.getId());
        }
        docMapper.delete(new LambdaQueryWrapper<KnowledgeDocument>()
                .eq(KnowledgeDocument::getKbId, kbId));

        // 删除知识库
        kbMapper.deleteById(kbId);
        log.info("KnowledgeBaseService: deleted kb '{}' (id={}) with {} documents",
                kb.getName(), kbId, docs.size());
    }

    /**
     * 列出所有知识库
     */
    public List<KnowledgeBase> listKnowledgeBases() {
        return kbMapper.selectList(
                new LambdaQueryWrapper<KnowledgeBase>()
                        .orderByDesc(KnowledgeBase::getUpdateTime));
    }

    /**
     * 获取知识库详情
     */
    public KnowledgeBase getKnowledgeBase(Long kbId) {
        KnowledgeBase kb = kbMapper.selectById(kbId);
        if (kb == null) {
            throw new RuntimeException("知识库不存在: id=" + kbId);
        }
        return kb;
    }

    /**
     * 获取知识库的文档列表
     */
    public List<KnowledgeDocument> getDocuments(Long kbId) {
        return docMapper.selectList(
                new LambdaQueryWrapper<KnowledgeDocument>()
                        .eq(KnowledgeDocument::getKbId, kbId)
                        .orderByDesc(KnowledgeDocument::getCreateTime));
    }

    /**
     * 更新知识库统计 (文档数、分块数)
     */
    @Transactional
    public void updateStats(Long kbId) {
        KnowledgeBase kb = kbMapper.selectById(kbId);
        if (kb == null) return;

        Long docCount = docMapper.selectCount(
                new LambdaQueryWrapper<KnowledgeDocument>().eq(KnowledgeDocument::getKbId, kbId));
        Long chunkCount = chunkMapper.selectCount(
                new LambdaQueryWrapper<KnowledgeChunk>().eq(KnowledgeChunk::getKbId, kbId));

        kb.setDocCount(docCount.intValue());
        kb.setChunkCount(chunkCount.intValue());
        kbMapper.updateById(kb);
    }
}
