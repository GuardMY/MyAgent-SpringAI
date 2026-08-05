package com.myagent.plugin.rag;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 文本分块器 — 预留扩展
 *
 * 支持多种分块策略：
 * - 固定大小分块 (基于字符数或Token估算)
 * - 句子级分块 (按标点自然分割)
 * - 段落级分块 (按空行分割)
 * - 语义分块 (基于标题/Markdown结构)
 *
 * 每个分块带重叠(overlap)以保持上下文连贯性
 */
@Component
public class TextChunker {

    /** 句子分割正则 */
    private static final Pattern SENTENCE_PATTERN = Pattern.compile(
            "(?<=[。！？.!?\\n])\\s*");

    /** 段落分割正则 */
    private static final Pattern PARAGRAPH_PATTERN = Pattern.compile(
            "\\n\\s*\\n");

    /**
     * 固定大小分块 (基于字符数)
     * @param text      原始文本
     * @param chunkSize 分块大小(字符数)
     * @param overlap   重叠字符数
     * @return 文本块列表
     */
    public List<TextChunk> fixedSizeChunk(String text, int chunkSize, int overlap) {
        List<TextChunk> chunks = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return chunks;
        }
        if (chunkSize <= 0) {
            throw new IllegalArgumentException("chunkSize must be greater than zero");
        }
        if (overlap < 0 || overlap >= chunkSize) {
            throw new IllegalArgumentException("overlap must be between zero (inclusive) and chunkSize (exclusive)");
        }

        int start = 0;
        int index = 0;
        while (start < text.length()) {
            int end = Math.min(start + chunkSize, text.length());

            // Prefer a natural boundary while preserving forward progress.
            if (end < text.length()) {
                int breakPoint = findBreakPoint(text, end);
                if (breakPoint > start) {
                    end = breakPoint;
                }
            }

            String chunkContent = text.substring(start, end);
            chunks.add(new TextChunk(
                    "chunk-" + index,
                    chunkContent,
                    index,
                    start,
                    end,
                    estimateTokens(chunkContent)
            ));

            if (end >= text.length()) {
                break;
            }

            int nextStart = end - overlap;
            start = nextStart > start ? nextStart : end;
            index++;
        }

        return chunks;
    }

    /**
     * 句子级分块
     * @param text        原始文本
     * @param maxSentences 每块最大句子数
     * @return 文本块列表
     */
    public List<TextChunk> sentenceChunk(String text, int maxSentences) {
        List<TextChunk> chunks = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return chunks;
        }

        String[] sentences = SENTENCE_PATTERN.split(text);
        StringBuilder buffer = new StringBuilder();
        int sentenceCount = 0;
        int chunkIndex = 0;
        int currentStart = 0;
        int currentPos = 0;

        for (String sentence : sentences) {
            if (sentence.isBlank()) continue;

            buffer.append(sentence).append("\n");
            sentenceCount++;
            currentPos += sentence.length() + 1;

            if (sentenceCount >= maxSentences) {
                chunks.add(new TextChunk(
                        "chunk-" + chunkIndex,
                        buffer.toString().trim(),
                        chunkIndex,
                        currentStart,
                        currentPos,
                        estimateTokens(buffer.toString())
                ));
                buffer = new StringBuilder();
                sentenceCount = 0;
                currentStart = currentPos;
                chunkIndex++;
            }
        }

        // 剩余内容
        if (!buffer.isEmpty()) {
            chunks.add(new TextChunk(
                    "chunk-" + chunkIndex,
                    buffer.toString().trim(),
                    chunkIndex,
                    currentStart,
                    currentPos,
                    estimateTokens(buffer.toString())
            ));
        }

        return chunks;
    }

    /**
     * 段落级分块
     */
    public List<TextChunk> paragraphChunk(String text, int maxParagraphs) {
        List<TextChunk> chunks = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return chunks;
        }

        String[] paragraphs = PARAGRAPH_PATTERN.split(text);
        StringBuilder buffer = new StringBuilder();
        int paraCount = 0;
        int chunkIndex = 0;
        int currentStart = 0;
        int currentPos = 0;

        for (String para : paragraphs) {
            if (para.isBlank()) continue;

            buffer.append(para).append("\n\n");
            paraCount++;
            currentPos += para.length() + 2;

            if (paraCount >= maxParagraphs) {
                chunks.add(new TextChunk(
                        "chunk-" + chunkIndex,
                        buffer.toString().trim(),
                        chunkIndex,
                        currentStart,
                        currentPos,
                        estimateTokens(buffer.toString())
                ));
                buffer = new StringBuilder();
                paraCount = 0;
                currentStart = currentPos;
                chunkIndex++;
            }
        }

        if (!buffer.isEmpty()) {
            chunks.add(new TextChunk(
                    "chunk-" + chunkIndex,
                    buffer.toString().trim(),
                    chunkIndex,
                    currentStart,
                    currentPos,
                    estimateTokens(buffer.toString())
            ));
        }

        return chunks;
    }

    /**
     * Markdown语义分块 (按标题分割)
     */
    public List<TextChunk> markdownChunk(String markdown) {
        List<TextChunk> chunks = new ArrayList<>();
        if (markdown == null || markdown.isEmpty()) {
            return chunks;
        }

        // 按 # 标题分割
        String[] sections = markdown.split("(?=^#{1,6}\\s)");
        int currentPos = 0;

        for (int i = 0; i < sections.length; i++) {
            String section = sections[i].trim();
            if (section.isEmpty()) continue;

            int startPos = currentPos;
            currentPos += sections[i].length();

            chunks.add(new TextChunk(
                    "chunk-" + i,
                    section,
                    i,
                    startPos,
                    currentPos,
                    estimateTokens(section)
            ));
        }

        return chunks;
    }

    /**
     * 在分块边界附近寻找自然断点
     */
    private int findBreakPoint(String text, int approximateEnd) {
        int searchStart = Math.max(0, approximateEnd - 50);
        int searchEnd = Math.min(text.length(), approximateEnd + 50);

        for (int i = approximateEnd; i > searchStart; i--) {
            char c = text.charAt(i);
            if (c == '\n' || c == '.' || c == '。' || c == '！' || c == '？') {
                return i + 1;
            }
        }
        return approximateEnd;
    }

    /**
     * 估算Token数 (简化): 英文≈4字符/token, 中文≈1.5字符/token
     */
    private int estimateTokens(String text) {
        if (text == null || text.isEmpty()) return 0;
        int chinese = 0, other = 0;
        for (char c : text.toCharArray()) {
            if (Character.UnicodeBlock.of(c) == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS) {
                chinese++;
            } else {
                other++;
            }
        }
        return (int) Math.ceil(other / 4.0 + chinese / 1.5);
    }

    /**
     * 文本块
     */
    public record TextChunk(
            String id,
            String content,
            int index,
            int startOffset,
            int endOffset,
            int estimatedTokens
    ) {}
}
