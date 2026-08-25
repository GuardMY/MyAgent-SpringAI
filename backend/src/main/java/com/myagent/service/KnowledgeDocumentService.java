package com.myagent.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.myagent.config.RagConfig;
import com.myagent.dao.entity.KnowledgeBase;
import com.myagent.dao.entity.KnowledgeChunk;
import com.myagent.dao.entity.KnowledgeDocument;
import com.myagent.dao.mapper.KnowledgeBaseMapper;
import com.myagent.dao.mapper.KnowledgeChunkMapper;
import com.myagent.dao.mapper.KnowledgeDocumentMapper;
import com.myagent.plugin.rag.DocumentParser;
import com.myagent.plugin.rag.DocumentCleaner;
import com.myagent.plugin.rag.EmbeddingService;
import com.myagent.plugin.rag.RagCacheVersionService;
import com.myagent.plugin.rag.SemanticChunker;
import com.myagent.plugin.rag.TextChunker;
import com.myagent.plugin.rag.VectorStore;
import com.myagent.plugin.rag.impl.DocumentParserRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

/**
 * 知识文档管理服务
 *
 * 核心摄入管线: Parse → Chunk → Embed → Store (→ MySQL metadata)
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KnowledgeDocumentService {

    private final KnowledgeBaseMapper kbMapper;
    private final KnowledgeDocumentMapper docMapper;
    private final KnowledgeChunkMapper chunkMapper;
    private final KnowledgeBaseService kbService;
    private final DocumentCleaner documentCleaner;
    private final TextChunker textChunker;
    private final SemanticChunker semanticChunker;
    private final EmbeddingService embeddingService;
    private final VectorStore vectorStore;
    private final DocumentParserRegistry parserRegistry;
    private final RagConfig ragConfig;

    // Optional to retain the existing constructor used by focused tests.
    private volatile RagCacheVersionService cacheVersionService;

    @Autowired(required = false)
    public void setCacheVersionService(RagCacheVersionService cacheVersionService) {
        this.cacheVersionService = cacheVersionService;
    }

    /**
     * 手动录入文档 (同步处理)
     */
    @Transactional
    public KnowledgeDocument addDocument(Long kbId, String title, String content, String fileType) {
        KnowledgeBase kb = kbMapper.selectById(kbId);
        if (kb == null) {
            throw new RuntimeException("知识库不存在: id=" + kbId);
        }

        // 创建文档记录
        KnowledgeDocument doc = new KnowledgeDocument();
        doc.setKbId(kbId);
        doc.setTitle(title);
        doc.setContent(content);
        doc.setFileType(fileType != null ? fileType : "text/markdown");
        doc.setSourceType("manual");
        doc.setStatus("processing");
        docMapper.insert(doc);

        // 立即执行摄入管线
        try {
            ingestDocument(doc, kb);
            doc.setStatus("completed");
        } catch (Exception e) {
            log.error("KnowledgeDocumentService: ingest failed for doc {}: {}", doc.getId(), e.getMessage(), e);
            doc.setStatus("failed");
            doc.setErrorMsg(e.getMessage());
        }
        docMapper.updateById(doc);
        kbService.updateStats(kbId);
        bumpRagVersion(kbId);

        log.info("KnowledgeDocumentService: added doc '{}' (id={}) to kb {} (status={})",
                title, doc.getId(), kbId, doc.getStatus());
        return doc;
    }

    /**
     * 上传文件录入
     */
    @Transactional
    public KnowledgeDocument uploadDocument(Long kbId, MultipartFile file) throws IOException {
        KnowledgeBase kb = kbMapper.selectById(kbId);
        if (kb == null) {
            throw new RuntimeException("知识库不存在: id=" + kbId);
        }

        String fileName = file.getOriginalFilename();
        String contentType = file.getContentType();
        if (contentType == null) {
            contentType = guessContentType(fileName);
        }

        // 读取文件内容
        String content;
        String encoding = "utf-8";

        // 对于文本类型直接读取字符串
        if (contentType != null && (contentType.startsWith("text/") ||
                contentType.contains("json") || contentType.contains("xml") ||
                contentType.contains("javascript") || contentType.contains("yaml"))) {
            content = new String(file.getBytes(), StandardCharsets.UTF_8);
        } else {
            // 二进制文件 → base64 编码，由 TikaDocumentParser 解码
            encoding = "base64";
            content = Base64.getEncoder().encodeToString(file.getBytes());
        }

        // 解析文档
        Map<String, String> meta = new HashMap<>();
        meta.put("title", fileName != null ? fileName : "uploaded_file");
        meta.put("file_type", contentType);
        meta.put("file_name", fileName != null ? fileName : "");
        meta.put("encoding", encoding);

        DocumentParser parser = parserRegistry.getParser(contentType);
        DocumentParser.ParsedDocument parsed = parser.parse(content, meta);

        // 创建文档记录
        KnowledgeDocument doc = new KnowledgeDocument();
        doc.setKbId(kbId);
        doc.setTitle(parsed.title());
        doc.setFileName(fileName);
        doc.setContent(parsed.content());
        doc.setFileType(contentType);
        doc.setSourceType("upload");
        doc.setStatus("processing");
        docMapper.insert(doc);

        // 执行摄入管线
        try {
            ingestDocumentContent(doc, kb, parsed.content());
            doc.setStatus("completed");
        } catch (Exception e) {
            log.error("KnowledgeDocumentService: upload ingest failed: {}", e.getMessage(), e);
            doc.setStatus("failed");
            doc.setErrorMsg(e.getMessage());
        }
        docMapper.updateById(doc);
        kbService.updateStats(kbId);
        bumpRagVersion(kbId);

        log.info("KnowledgeDocumentService: uploaded '{}' (id={}) to kb {} (status={})",
                fileName, doc.getId(), kbId, doc.getStatus());
        return doc;
    }

    /**
     * 删除文档及关联分块
     */
    @Transactional
    public void deleteDocument(Long docId) {
        KnowledgeDocument doc = docMapper.selectById(docId);
        if (doc == null) {
            throw new RuntimeException("文档不存在: id=" + docId);
        }

        // 删除当前向量存储中的向量
        List<KnowledgeChunk> chunks = chunkMapper.findByDocId(docId);
        for (KnowledgeChunk chunk : chunks) {
            try {
                vectorStore.delete(chunk.getVectorId());
            } catch (Exception e) {
                log.warn("Failed to delete vector {}: {}", chunk.getVectorId(), e.getMessage());
            }
        }

        // 删除 MySQL 分块和文档
        chunkMapper.deleteByDocId(docId);
        docMapper.deleteById(docId);
        kbService.updateStats(doc.getKbId());
        bumpRagVersion(doc.getKbId());

        log.info("KnowledgeDocumentService: deleted doc id={} with {} chunks",
                docId, chunks.size());
    }

    /**
     * 获取文档分块
     */
    public List<KnowledgeChunk> getDocumentChunks(Long docId) {
        return chunkMapper.findByDocId(docId);
    }

    /**
     * 重新处理文档 (异步)
     */
    @Async
    @Transactional
    public void reprocessDocument(Long docId) {
        KnowledgeDocument doc = docMapper.selectById(docId);
        if (doc == null) {
            log.warn("reprocessDocument: doc not found id={}", docId);
            return;
        }

        KnowledgeBase kb = kbMapper.selectById(doc.getKbId());
        if (kb == null) {
            log.warn("reprocessDocument: kb not found id={}", doc.getKbId());
            return;
        }

        // 清理旧分块
        List<KnowledgeChunk> oldChunks = chunkMapper.findByDocId(docId);
        for (KnowledgeChunk chunk : oldChunks) {
            try {
                vectorStore.delete(chunk.getVectorId());
            } catch (Exception e) {
                log.warn("Failed to delete old vector: {}", e.getMessage());
            }
        }
        chunkMapper.deleteByDocId(docId);
        // Old vectors are no longer a valid corpus even while async
        // reprocessing is in progress.
        bumpRagVersion(doc.getKbId());

        // 重新摄入
        doc.setStatus("processing");
        docMapper.updateById(doc);

        try {
            ingestDocument(doc, kb);
            doc.setStatus("completed");
            doc.setErrorMsg(null);
        } catch (Exception e) {
            log.error("reprocessDocument: failed: {}", e.getMessage(), e);
            doc.setStatus("failed");
            doc.setErrorMsg(e.getMessage());
        }
        docMapper.updateById(doc);
        kbService.updateStats(doc.getKbId());
        bumpRagVersion(doc.getKbId());
    }

    // ─── Core Ingestion Pipeline ────────────────────────────────────

    /**
     * 核心摄入管线 (对已解析内容)
     */
    private void ingestDocument(KnowledgeDocument doc, KnowledgeBase kb) {
        String content = doc.getContent();
        if (content == null || content.isBlank()) {
            throw new RuntimeException("文档内容为空");
        }
        ingestDocumentContent(doc, kb, content);
    }

    /**
     * 摄入管线: Parse → Chunk → Embed → Store
     */
    private void ingestDocumentContent(KnowledgeDocument doc, KnowledgeBase kb, String content) {
        int chunkSize = kb.getChunkSize() != null ? kb.getChunkSize()
                : ragConfig.getChunk().getDefaultSize();
        int overlap = kb.getChunkOverlap() != null ? kb.getChunkOverlap()
                : ragConfig.getChunk().getDefaultOverlap();
        String strategy = kb.getChunkStrategy() != null && !kb.getChunkStrategy().isBlank()
                ? kb.getChunkStrategy() : ragConfig.getChunk().getStrategy();

        // 1. 清洗噪声（页眉页脚/目录/页码/水印式重复行）后按策略分块
        String cleaned = documentCleaner.clean(content);
        if (cleaned == null || cleaned.isBlank()) {
            throw new RuntimeException("文档内容清洗后为空");
        }
        List<TextChunker.TextChunk> chunks = "semantic".equals(strategy)
                ? semanticChunker.chunk(cleaned, chunkSize, overlap)
                : textChunker.chunk(cleaned, strategy, chunkSize, overlap);
        log.info("Ingestion: doc {} chunked into {} pieces (strategy={}, size={}, overlap={})",
                doc.getId(), chunks.size(), strategy, chunkSize, overlap);

        if (chunks.isEmpty()) {
            throw new RuntimeException("文档分块结果为空");
        }

        // 2. 批量 Embedding
        List<String> chunkTexts = chunks.stream()
                .map(TextChunker.TextChunk::content)
                .collect(Collectors.toList());
        List<float[]> vectors = embeddingService.embedBatch(chunkTexts);
        if (vectors == null || vectors.size() != chunks.size()) {
            throw new IllegalStateException("Embedding result count mismatch");
        }

        // 3. 向量入库 + MySQL 元数据写入
        List<KnowledgeChunk> chunkEntities = new ArrayList<>();
        for (int i = 0; i < chunks.size(); i++) {
            TextChunker.TextChunk chunk = chunks.get(i);
            float[] vector = vectors.get(i);
            if (vector == null) {
                throw new IllegalStateException("Embedding result contains an empty vector");
            }
            String vectorId = "doc-" + doc.getId() + "-chunk-" + chunk.index();

            // 当前向量存储写入向量（携带完整元数据：文档名、来源、版本、时间、权限标签）
            Map<String, String> meta = buildChunkMetadata(doc, chunk);
            vectorStore.insert(vectorId, vector, meta);

            // MySQL 存储元数据
            KnowledgeChunk chunkEntity = new KnowledgeChunk();
            chunkEntity.setDocId(doc.getId());
            chunkEntity.setKbId(doc.getKbId());
            chunkEntity.setChunkIndex(chunk.index());
            chunkEntity.setContent(chunk.content());
            chunkEntity.setVectorId(vectorId);
            chunkEntity.setTokenCount(chunk.estimatedTokens());
            chunkEntities.add(chunkEntity);
        }

        // 批量写入 MySQL
        for (KnowledgeChunk ce : chunkEntities) {
            chunkMapper.insert(ce);
        }

        // 更新文档统计
        doc.setChunkCount(chunks.size());
        docMapper.updateById(doc);

        log.info("Ingestion: doc {} ingested {} chunks successfully", doc.getId(), chunks.size());
    }

    private Map<String, String> buildChunkMetadata(KnowledgeDocument doc,
                                                   TextChunker.TextChunk chunk) {
        Map<String, String> meta = new HashMap<>();
        meta.put("content", chunk.content());
        meta.put("kb_id", String.valueOf(doc.getKbId()));
        meta.put("doc_id", String.valueOf(doc.getId()));
        meta.put("chunk_index", String.valueOf(chunk.index()));
        meta.put("doc_title", doc.getTitle() == null ? "" : doc.getTitle());
        meta.put("file_name", doc.getFileName() == null ? "" : doc.getFileName());
        meta.put("source_type", doc.getSourceType() == null ? "" : doc.getSourceType());
        meta.put("file_type", doc.getFileType() == null ? "" : doc.getFileType());
        meta.put("doc_time", doc.getCreateTime() != null
                ? doc.getCreateTime().toString() : LocalDateTime.now().toString());
        meta.put("version", "v1");
        meta.put("permission", "public");
        return meta;
    }

    /**
     * 根据文件扩展名猜测 Content-Type
     */
    private String guessContentType(String fileName) {
        if (fileName == null) return "application/octet-stream";

        String lower = fileName.toLowerCase();
        if (lower.endsWith(".pdf")) return "application/pdf";
        if (lower.endsWith(".docx")) return "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
        if (lower.endsWith(".doc")) return "application/msword";
        if (lower.endsWith(".xlsx")) return "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
        if (lower.endsWith(".md") || lower.endsWith(".markdown")) return "text/markdown";
        if (lower.endsWith(".txt") || lower.endsWith(".log")) return "text/plain";
        if (lower.endsWith(".html") || lower.endsWith(".htm")) return "text/html";
        if (lower.endsWith(".csv")) return "text/csv";
        if (lower.endsWith(".json")) return "application/json";
        if (lower.endsWith(".xml")) return "text/xml";
        return "application/octet-stream";
    }

    private void bumpRagVersion(Long kbId) {
        if (cacheVersionService != null) {
            cacheVersionService.bump(kbId);
        }
    }
}
