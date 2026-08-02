package com.myagent.plugin.rag.impl;

import com.myagent.plugin.rag.DocumentParser;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 纯文本文档解析器
 *
 * 支持的 MIME 类型:
 * - text/plain (.txt, .log, .csv)
 * - text/markdown (.md, .markdown)
 * - text/html (简单处理)
 *
 * 对于 Markdown 文件，保留原始格式以利于语义分块。
 */
@Slf4j
@Component
public class TextDocumentParser implements DocumentParser {

    @Override
    public ParsedDocument parse(String rawContent, Map<String, String> metadata) {
        String title = metadata.getOrDefault("title", "Untitled");
        String fileType = metadata.getOrDefault("file_type", "text/plain");

        // 对于 Markdown，提取第一个 # 标题作为文档标题
        if ("text/markdown".equals(fileType) || "markdown".equals(fileType)) {
            String extractedTitle = extractMarkdownTitle(rawContent);
            if (extractedTitle != null) {
                title = extractedTitle;
            }
        }

        // 构建章节列表 (对纯文本，按段落分割)
        List<DocumentSection> sections = extractSections(rawContent);

        return new ParsedDocument(title, rawContent, metadata, sections);
    }

    @Override
    public List<String> supportedTypes() {
        return List.of(
                "text/plain",
                "text/markdown",
                "text/html",
                "text/csv",
                "text"
        );
    }

    // ─── Private helpers ────────────────────────────────────────────

    private String extractMarkdownTitle(String content) {
        if (content == null) return null;
        String[] lines = content.split("\\n");
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.startsWith("# ") && !trimmed.startsWith("## ")) {
                return trimmed.substring(2).trim();
            }
        }
        return null;
    }

    private List<DocumentSection> extractSections(String content) {
        List<DocumentSection> sections = new ArrayList<>();
        if (content == null || content.isEmpty()) return sections;

        // 按空行分割为段落
        String[] paragraphs = content.split("\\n\\s*\\n");
        int offset = 0;

        for (int i = 0; i < paragraphs.length; i++) {
            String para = paragraphs[i].trim();
            if (para.isEmpty()) continue;

            int startOffset = offset;
            int endOffset = offset + para.length();
            offset = endOffset + 2; // 跳过段落分隔

            // 尝试提取标题
            String heading = null;
            String[] lines = para.split("\\n");
            if (lines[0].trim().startsWith("#")) {
                heading = lines[0].trim().replaceAll("^#+\\s*", "");
            }

            sections.add(new DocumentSection(
                    heading,
                    para,
                    i + 1,         // pageNumber 用作段落序号
                    startOffset,
                    endOffset
            ));
        }

        return sections;
    }
}
