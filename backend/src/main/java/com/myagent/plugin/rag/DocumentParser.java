package com.myagent.plugin.rag;

import java.util.List;
import java.util.Map;

/**
 * 文档解析器接口 — 预留扩展
 * 支持多种文档格式的解析，输出结构化文本内容
 */
public interface DocumentParser {

    /**
     * 解析文档内容
     * @param rawContent 原始文档内容 (字节数组或文本)
     * @param metadata   文档元数据 (文件名、类型、来源等)
     * @return 解析后的结构化文档
     */
    ParsedDocument parse(String rawContent, Map<String, String> metadata);

    /**
     * 支持的文档类型列表
     * @return MIME类型列表，如 ["text/plain", "text/markdown", "application/pdf"]
     */
    List<String> supportedTypes();

    /**
     * 解析后的文档
     */
    record ParsedDocument(
            String title,
            String content,
            Map<String, String> metadata,
            List<DocumentSection> sections
    ) {}

    /**
     * 文档段落/章节
     */
    record DocumentSection(
            String heading,
            String content,
            int pageNumber,
            int startOffset,
            int endOffset
    ) {}
}
