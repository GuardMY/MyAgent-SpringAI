package com.myagent.plugin.rag.impl;

import com.myagent.plugin.rag.DocumentParser;
import lombok.extern.slf4j.Slf4j;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.AutoDetectParser;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.BodyContentHandler;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Apache Tika 通用文档解析器
 *
 * 支持通过 Apache Tika 自动检测并解析多种文档格式:
 * - PDF (.pdf)
 * - Microsoft Word (.docx, .doc)
 * - Microsoft Excel (.xlsx, .xls)
 * - OpenDocument (.odt, .ods)
 * - HTML (.html)
 * - 纯文本 (.txt, .md)
 *
 * 注意: 对于 Markdown 和纯文本，TextDocumentParser 更合适。
 * TikaDocumentParser 主用于二进制文档格式。
 *
 * 依赖: tika-core + tika-parsers-standard-package (已在 pom.xml 中)
 */
@Slf4j
@Component
public class TikaDocumentParser implements DocumentParser {

    @Override
    public ParsedDocument parse(String rawContent, Map<String, String> metadata) {
        String title = metadata.getOrDefault("title", "Untitled");
        String fileType = metadata.getOrDefault("file_type", "application/octet-stream");

        try {
            AutoDetectParser parser = new AutoDetectParser();
            BodyContentHandler handler = new BodyContentHandler(-1); // 不限制长度
            Metadata tikaMeta = new Metadata();
            tikaMeta.set("resourceName", metadata.getOrDefault("file_name", "document"));

            byte[] bytes = rawContent.getBytes(StandardCharsets.UTF_8);
            // 对于非文本文件的处理，实际场景中 rawContent 应为 base64 编码的字节数组
            // 这里处理 base64 输入
            if (metadata.containsKey("encoding") && "base64".equals(metadata.get("encoding"))) {
                bytes = java.util.Base64.getDecoder().decode(rawContent);
            }

            try (InputStream is = new ByteArrayInputStream(bytes)) {
                ParseContext context = new ParseContext();
                parser.parse(is, handler, tikaMeta, context);
            }

            String parsedContent = handler.toString().trim();

            // 从 Tika 元数据中提取标题
            String tikaTitle = tikaMeta.get("title");
            if (tikaTitle != null && !tikaTitle.isBlank()) {
                title = tikaTitle;
            }

            // 对解析结果按段落构建章节
            List<DocumentSection> sections = buildSections(parsedContent);

            log.info("TikaDocumentParser: parsed '{}', {} chars, {} sections",
                    title, parsedContent.length(), sections.size());

            return new ParsedDocument(title, parsedContent, metadata, sections);

        } catch (Exception e) {
            log.error("TikaDocumentParser: parse failed for '{}': {}", title, e.getMessage(), e);
            // 降级: 返回原始内容
            return new ParsedDocument(title, rawContent, metadata, List.of());
        }
    }

    @Override
    public List<String> supportedTypes() {
        return List.of(
                "application/pdf",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document", // .docx
                "application/msword",                                                       // .doc
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",       // .xlsx
                "application/vnd.ms-excel",                                                  // .xls
                "application/vnd.oasis.opendocument.text",                                   // .odt
                "text/html",
                "application/xml",
                "text/xml"
        );
    }

    private List<DocumentSection> buildSections(String content) {
        List<DocumentSection> sections = new ArrayList<>();
        if (content == null || content.isEmpty()) return sections;

        String[] paragraphs = content.split("\\n\\s*\\n");
        int offset = 0;

        for (int i = 0; i < paragraphs.length; i++) {
            String para = paragraphs[i].trim();
            if (para.isEmpty()) continue;

            int startOffset = offset;
            int endOffset = offset + para.length();
            offset = endOffset + 2;

            String heading = null;
            // 检查是否看起来像标题（前50字符内包含标题关键词）
            if (para.length() < 100 && para.split("\\n").length == 1) {
                heading = para.length() > 80 ? para.substring(0, 80) + "..." : para;
            }

            sections.add(new DocumentSection(heading, para, i + 1, startOffset, endOffset));
        }

        return sections;
    }
}
