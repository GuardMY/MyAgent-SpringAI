package com.myagent.plugin.rag.impl;

import com.myagent.plugin.rag.DocumentParser;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 文档解析器注册中心
 *
 * 根据文件类型 (MIME type) 自动路由到合适的解析器。
 * 优先级: TextDocumentParser > TikaDocumentParser
 *
 * 使用方式:
 *   DocumentParser parser = registry.getParser("text/markdown");
 *   ParsedDocument doc = parser.parse(content, metadata);
 */
@Slf4j
@Component
public class DocumentParserRegistry {

    private final Map<String, DocumentParser> parserMap = new HashMap<>();
    private final DocumentParser defaultParser;

    public DocumentParserRegistry(List<DocumentParser> parsers) {
        for (DocumentParser parser : parsers) {
            for (String type : parser.supportedTypes()) {
                // 文本解析器优先级更高 (先注册的会被后注册的覆盖? 不，我们保留第一个)
                if (!parserMap.containsKey(type.toLowerCase())) {
                    parserMap.put(type.toLowerCase(), parser);
                }
            }
        }
        // 默认使用 TikaDocumentParser (处理未知格式)
        this.defaultParser = parsers.stream()
                .filter(p -> p instanceof TikaDocumentParser)
                .findFirst()
                .orElseGet(() -> parsers.isEmpty() ? null : parsers.get(0));

        log.info("DocumentParserRegistry: registered {} parsers for {} MIME types",
                parsers.size(), parserMap.size());
    }

    /**
     * 根据 MIME 类型获取解析器
     * @param mimeType MIME 类型 (如 "text/markdown", "application/pdf")
     * @return 匹配的 DocumentParser，未找到时返回默认解析器
     */
    public DocumentParser getParser(String mimeType) {
        if (mimeType == null) return defaultParser;

        DocumentParser parser = parserMap.get(mimeType.toLowerCase());
        if (parser != null) {
            return parser;
        }

        // 尝试模糊匹配 (如 text/* → text/plain)
        for (Map.Entry<String, DocumentParser> entry : parserMap.entrySet()) {
            if (mimeType.startsWith(entry.getKey().replace("*", ""))) {
                return entry.getValue();
            }
        }

        log.debug("DocumentParserRegistry: no parser for '{}', using default", mimeType);
        return defaultParser;
    }

    /**
     * 获取所有支持的 MIME 类型
     */
    public Set<String> getSupportedTypes() {
        return parserMap.keySet();
    }

    /**
     * 判断是否支持指定的 MIME 类型
     */
    public boolean supports(String mimeType) {
        return mimeType != null && (
                parserMap.containsKey(mimeType.toLowerCase()) ||
                parserMap.keySet().stream().anyMatch(k -> mimeType.startsWith(k.replace("*", "")))
        );
    }
}
