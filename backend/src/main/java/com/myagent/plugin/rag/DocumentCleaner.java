package com.myagent.plugin.rag;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 文档清洗器 — 生产级 RAG 的第一道工序。
 *
 * 处理 PDF/Word/Markdown 提取后常见的噪声：
 * - 页眉页脚（整篇文档重复出现的相同行）
 * - 页码行、第 X 页 / Page X / x / y 页脚
 * - 目录标题与目录条目（含前导章节号 + 尾部页码）
 * - BOM、Windows 换行符、连续空行
 *
 * 清洗在分块之前执行，避免噪声进入 chunk 与向量。
 */
@Component
public class DocumentCleaner {

    private static final Pattern PAGE_NUMBER_ONLY = Pattern.compile(
            "^\\s*[-—–]?\\s*\\d{1,4}\\s*[-—–]?\\s*$");

    private static final Pattern FOOTER_LINE = Pattern.compile(
            "^(?:第\\s*\\d+\\s*页|page\\s*\\d+|\\d+\\s*/\\s*\\d+)$",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern TOC_TITLE = Pattern.compile(
            "^\\s*(?:目\\s*录|contents)\\s*$", Pattern.CASE_INSENSITIVE);

    /** 目录条目：第X章 / 1.2.3 开头，正文与页码之间至少两个空格。 */
    private static final Pattern TOC_ENTRY = Pattern.compile(
            "^\\s*(?:第[一二三四五六七八九十百千0-9]+[章节篇部分]|(?:[0-9]+\\.)+[0-9]+)"
                    + "\\s+\\S.{0,80}?(?:[.．·…]{3,}|\\s{2,})[-—–]?\\s*\\d{1,4}\\s*$");

    /** 同一行（trim 后）出现至少 3 次视为页眉/页脚重复片段。 */
    private static final int REPEATED_LINE_THRESHOLD = 3;

    /**
     * 清洗文档文本。
     *
     * @param content 原始提取文本
     * @return 清洗后的文本；入参为 null 时返回 null
     */
    public String clean(String content) {
        if (content == null) {
            return null;
        }
        String normalized = content
                .replace("\uFEFF", "")
                .replace("\r\n", "\n")
                .replace('\r', '\n');
        if (normalized.isBlank()) {
            return "";
        }

        Map<String, Integer> lineCounts = new LinkedHashMap<>();
        for (String line : normalized.split("\n", -1)) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty()) {
                lineCounts.merge(trimmed, 1, Integer::sum);
            }
        }

        List<String> kept = new ArrayList<>();
        for (String line : normalized.split("\n", -1)) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                kept.add("");
            } else if (!isNoiseLine(trimmed, lineCounts)) {
                kept.add(trimmed);
            }
        }

        String joined = String.join("\n", kept);
        // 将 3 行及以上连续空行压缩为段落分隔。
        return joined.replaceAll("(?:\\n\\s*){3,}", "\n\n").trim();
    }

    private boolean isNoiseLine(String line, Map<String, Integer> lineCounts) {
        return PAGE_NUMBER_ONLY.matcher(line).matches()
                || FOOTER_LINE.matcher(line).matches()
                || TOC_TITLE.matcher(line).matches()
                || TOC_ENTRY.matcher(line).matches()
                || lineCounts.getOrDefault(line, 0) >= REPEATED_LINE_THRESHOLD;
    }
}
