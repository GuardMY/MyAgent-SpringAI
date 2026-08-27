package com.myagent.plugin.tool.impl;

import com.myagent.plugin.tool.ToolDefinition;
import com.myagent.plugin.tool.ToolExecutor;
import lombok.extern.slf4j.Slf4j;
import org.apache.tika.Tika;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.AutoDetectParser;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.Parser;
import org.apache.tika.sax.BodyContentHandler;
import org.springframework.stereotype.Component;

import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;

/**
 * 文件读取工具 — 对标 ChatGPT 文件分析 / Claude 文件上传 / Kimi 200万字长文
 *
 * 支持多种文件格式：
 * - 文本: .txt, .md, .json, .xml, .csv, .log, .yaml, .html
 * - 文档: .pdf, .doc, .docx, .ppt, .pptx
 * - 表格: .xls, .xlsx
 * - 代码: .java, .py, .js, .ts, .go, .rs, .sql, .sh 等
 *
 * 使用 Apache Tika 做通用格式解析，POI 增强 Office 文档处理，PDFBox 增强 PDF 处理。
 * 对标主流 Agent 产品，自动截断过长内容。
 */
@Slf4j
@Component
public class FileReaderTool implements ToolExecutor {

    private final Tika tika = new Tika();
    private static final String NAME = "file_reader";
    private static final long MAX_FILE_SIZE = 50 * 1024 * 1024; // 50MB
    private static final int MAX_OUTPUT_CHARS = 50_000;

    /** 允许的文件扩展名 */
    private static final List<String> ALLOWED_EXTENSIONS = List.of(
            "txt", "md", "json", "xml", "csv", "log", "yaml", "yml", "html", "htm",
            "pdf", "doc", "docx", "ppt", "pptx", "xls", "xlsx",
            "java", "py", "js", "ts", "go", "rs", "rb", "php", "c", "cpp", "h",
            "sql", "sh", "bash", "zsh", "ps1", "bat", "cfg", "ini", "env", "toml",
            "css", "scss", "less", "vue", "jsx", "tsx", "kt", "swift", "scala"
    );

    @Override
    public ToolResult execute(Map<String, Object> parameters) {
        long start = System.currentTimeMillis();
        String filePath = (String) parameters.getOrDefault("file_path", "");
        boolean includeMetadata = Boolean.TRUE.equals(parameters.get("include_metadata"));

        if (filePath == null || filePath.isBlank()) {
            return ToolResult.fail("文件路径不能为空", System.currentTimeMillis() - start);
        }

        Path path = Paths.get(filePath);
        if (!Files.exists(path)) {
            return ToolResult.fail("文件不存在: " + filePath, System.currentTimeMillis() - start);
        }

        // 扩展名检查
        String fileName = path.getFileName().toString();
        String ext = fileName.contains(".")
                ? fileName.substring(fileName.lastIndexOf('.') + 1).toLowerCase()
                : "";
        if (!ext.isEmpty() && !ALLOWED_EXTENSIONS.contains(ext)) {
            return ToolResult.fail("不支持的文件类型: ." + ext + " (允许的类型: " + ALLOWED_EXTENSIONS + ")",
                    System.currentTimeMillis() - start);
        }

        try {
            if (Files.size(path) > MAX_FILE_SIZE) {
                return ToolResult.fail("文件过大 (最大50MB): " + filePath,
                        System.currentTimeMillis() - start);
            }

            String content = parseFile(path, includeMetadata);
            long duration = System.currentTimeMillis() - start;

            log.info("FileReader completed: path={}, size={}bytes, duration={}ms",
                    filePath, Files.size(path), duration);
            return ToolResult.ok(content, duration);

        } catch (Exception e) {
            log.error("FileReader failed: path={}", filePath, e);
            return ToolResult.fail("文件读取失败: " + e.getMessage(),
                    System.currentTimeMillis() - start);
        }
    }

    /**
     * 使用 Apache Tika 自动检测并解析文件 — 对标 ChatGPT 的多格式支持
     */
    private String parseFile(Path filePath, boolean includeMetadata) throws Exception {
        Metadata metadata = new Metadata();
        metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, filePath.getFileName().toString());

        BodyContentHandler handler = new BodyContentHandler(MAX_OUTPUT_CHARS + 5000);
        Parser parser = new AutoDetectParser();
        ParseContext context = new ParseContext();

        try (InputStream is = Files.newInputStream(filePath)) {
            parser.parse(is, handler, metadata, context);
        }

        String detectedType = tika.detect(filePath);
        String content = handler.toString();

        StringBuilder result = new StringBuilder();
        result.append("## 文件信息\n");
        result.append("- 文件名: ").append(filePath.getFileName()).append("\n");
        result.append("- 检测类型: ").append(detectedType).append("\n");
        result.append("- 大小: ").append(formatSize(Files.size(filePath))).append("\n");

        if (includeMetadata) {
            String author = metadata.get("dc:creator");
            String date = metadata.get("dcterms:created");
            String title = metadata.get("dc:title");
            if (author != null) result.append("- 作者: ").append(author).append("\n");
            if (date != null) result.append("- 创建日期: ").append(date).append("\n");
            if (title != null) result.append("- 标题: ").append(title).append("\n");
        }

        result.append("\n## 文件内容\n```\n");

        if (content.length() > MAX_OUTPUT_CHARS) {
            content = content.substring(0, MAX_OUTPUT_CHARS)
                    + "\n\n... [内容已截断，原长度: " + content.length() + " 字符]";
        }
        result.append(content.isBlank() ? "(文件为空或无法解析文本内容)" : content);
        result.append("\n```");

        return result.toString();
    }

    private String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format("%.1f KB", bytes / 1024.0);
        if (bytes < 1024 * 1024 * 1024) return String.format("%.1f MB", bytes / (1024.0 * 1024));
        return String.format("%.2f GB", bytes / (1024.0 * 1024 * 1024));
    }

    @Override
    public ValidationResult validate(Map<String, Object> parameters) {
        String filePath = (String) parameters.getOrDefault("file_path", "");
        if (filePath.isBlank()) {
            return ValidationResult.fail("参数 file_path 不能为空");
        }
        return ValidationResult.ok();
    }

    @Override
    public ToolDefinition getDefinition() {
        return ToolDefinition.builder()
                .name(NAME)
                .description("""
                        文件读取工具：读取并解析多种格式的文件内容。
                        支持格式：
                        - 文本：txt, md, json, xml, csv, log, html
                        - 文档：pdf, doc, docx, ppt, pptx
                        - 表格：xls, xlsx
                        - 代码：java, py, js, ts, go, sql 等

                        适用于：
                        - 分析上传的文档内容
                        - 读取项目代码文件
                        - 解析数据文件 (CSV/JSON/XML)
                        - 阅读日志文件并分析错误""")
                .parametersSchema(Map.of(
                        "type", "object",
                        "properties", Map.of(
                                "file_path", Map.of("type", "string", "description", "文件在服务器上的完整路径"),
                                "include_metadata", Map.of("type", "boolean", "description", "是否包含文件元数据(作者、创建日期等)，默认false")
                        ),
                        "required", List.of("file_path")
                ))
                .category("function")
                .requireAuth(false)
                .enabled(false)
                .timeout(30000)
                .build();
    }

    @Override
    public String getName() {
        return NAME;
    }
}
