package com.myagent.plugin.rag;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 文本分块器
 *
 * 支持多种分块策略：
 * - recursive：标题 → 段落 → 句子 → 硬切的递归分块（默认）
 * - fixed：固定大小分块（优先自然边界 + overlap）
 * - markdown：按 Markdown 标题分块
 * - sentence / paragraph：句子 / 段落分块
 * - faq：问答对分块，问答对直接作为一个 chunk
 */
@Component
public class TextChunker {

    /** 句子分割正则 */
    private static final Pattern SENTENCE_PATTERN = Pattern.compile(
            "(?<=[。！？.!?\\n])\\s*");

    /** 段落分割正则 */
    private static final Pattern PARAGRAPH_PATTERN = Pattern.compile(
            "\\n\\s*\\n");

    /** Markdown 标题（行首 # 1~6 级） */
    private static final Pattern MARKDOWN_HEADING = Pattern.compile(
            "(?m)(?=^#{1,6}\\s)");

    /** 带标签的问答行：Q：/ 问：/ 问题： */
    private static final Pattern QUESTION_LINE = Pattern.compile(
            "^\\s*(?:Q|问|问题)\\s*[：:]\\s*(.+)$", Pattern.CASE_INSENSITIVE);

    /** 带标签的答案行：A：/ 答：/ 答案： */
    private static final Pattern ANSWER_LINE = Pattern.compile(
            "^\\s*(?:A|答|答案)\\s*[：:]\\s*(.+)$", Pattern.CASE_INSENSITIVE);

    /**
     * 按策略分块。
     *
     * @param strategy  recursive | fixed | markdown | sentence | paragraph | faq
     * @throws IllegalArgumentException 未知策略时抛出，不做静默回退
     */
    public List<TextChunk> chunk(String text, String strategy, int chunkSize, int overlap) {
        String normalized = strategy == null ? "" : strategy.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "fixed" -> fixedSizeChunk(text, chunkSize, overlap);
            case "recursive" -> recursiveChunk(text, chunkSize, overlap);
            case "markdown" -> markdownChunk(text);
            case "sentence" -> sentenceChunk(text, 8);
            case "paragraph" -> paragraphChunk(text, 3);
            case "faq" -> faqChunk(text, chunkSize, overlap);
            default -> throw new IllegalArgumentException("未知分块策略: " + strategy);
        };
    }

    /** 按句子标点拆句，供语义分块等策略复用。 */
    static List<String> splitSentences(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        List<String> sentences = new ArrayList<>();
        for (String sentence : SENTENCE_PATTERN.split(text)) {
            if (!sentence.isBlank()) {
                sentences.add(sentence.trim());
            }
        }
        return sentences;
    }

    /** Token 估算（英文≈4字符/token，中文≈1.5字符/token）。 */
    public static int estimateTokenCount(String text) {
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
     * 固定大小分块 (基于字符数)
     * @param text      原始文本
     * @param chunkSize 分块大小(字符数)
     * @param overlap   重叠字符数
     * @return 文本块列表
     */
    public List<TextChunk> fixedSizeChunk(String text, int chunkSize, int overlap) {
        validateChunkArgs(chunkSize, overlap);
        List<TextChunk> chunks = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return chunks;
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
     * 递归分块：标题 → 段落 → 句子 → 硬切。
     *
     * Markdown 标题作为第一层语义边界；超出 chunkSize 的章节再交给
     * {@link #fixedSizeChunk}，其断点优先落在段落、换行、句子标点，
     * 从而保证逻辑完整并保留 overlap。
     */
    public List<TextChunk> recursiveChunk(String text, int chunkSize, int overlap) {
        validateChunkArgs(chunkSize, overlap);
        if (text == null || text.isBlank()) {
            return List.of();
        }
        String trimmed = text.trim();
        if (trimmed.length() <= chunkSize) {
            return List.of(new TextChunk("chunk-0", trimmed, 0, 0,
                    trimmed.length(), estimateTokens(trimmed)));
        }

        List<TextChunk> result = new ArrayList<>();
        for (String section : splitMarkdownSections(trimmed)) {
            if (section.length() <= chunkSize) {
                result.add(toChunk(result.size(), section));
                continue;
            }
            for (TextChunk sub : fixedSizeChunk(section, chunkSize, overlap)) {
                result.add(toChunk(result.size(), sub.content()));
            }
        }
        return result;
    }

    /**
     * FAQ 分块：优先按问答对切分，每个 QA 对作为一个独立 chunk。
     *
     * 支持两种写法：
     * - 标签式：Q：... / A：...
     * - Markdown 标题式：## 问题？ + 答案段落
     * 未识别到问答结构时回退到递归分块。
     */
    public List<TextChunk> faqChunk(String text, int chunkSize, int overlap) {
        validateChunkArgs(chunkSize, overlap);
        if (text == null || text.isBlank()) {
            return List.of();
        }

        List<FaqPair> pairs = extractFaqPairs(text);
        if (pairs.isEmpty()) {
            return recursiveChunk(text, chunkSize, overlap);
        }

        List<TextChunk> result = new ArrayList<>();
        for (FaqPair pair : pairs) {
            String content = pair.question() + "\n" + pair.answer();
            if (content.length() <= chunkSize) {
                result.add(toChunk(result.size(), content));
            } else {
                for (TextChunk sub : recursiveChunk(content, chunkSize, overlap)) {
                    result.add(toChunk(result.size(), sub.content()));
                }
            }
        }
        return result;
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
        String[] sections = MARKDOWN_HEADING.split(markdown);
        for (String raw : sections) {
            String section = raw.trim();
            if (section.isEmpty()) continue;
            chunks.add(toChunk(chunks.size(), section));
        }

        return chunks;
    }

    /**
     * 在分块边界附近寻找自然断点
     * 优先级：段落空行 → 换行 → 句子标点，找不到才硬切。
     */
    private int findBreakPoint(String text, int approximateEnd) {
        int searchStart = Math.max(0, approximateEnd - 120);

        int paragraph = lastIndexOf(text, "\n\n", approximateEnd, searchStart);
        if (paragraph >= searchStart) {
            return paragraph + 2;
        }
        int newline = lastIndexOf(text, "\n", approximateEnd, searchStart);
        if (newline >= searchStart) {
            return newline + 1;
        }

        for (int i = approximateEnd; i > searchStart; i--) {
            char c = text.charAt(i);
            if (c == '.' || c == '。' || c == '！' || c == '？' || c == '!') {
                return i + 1;
            }
        }
        return approximateEnd;
    }

    private int lastIndexOf(String text, String needle, int fromIndex, int minIndex) {
        int index = text.lastIndexOf(needle, fromIndex);
        return index >= minIndex ? index : -1;
    }

    private List<String> splitMarkdownSections(String text) {
        List<String> sections = new ArrayList<>();
        for (String raw : MARKDOWN_HEADING.split(text)) {
            String section = raw.trim();
            if (!section.isEmpty()) {
                sections.add(section);
            }
        }
        return sections;
    }

    private List<FaqPair> extractFaqPairs(String text) {
        List<FaqPair> pairs = new ArrayList<>();
        String question = null;
        StringBuilder answer = new StringBuilder();

        for (String line : text.split("\n")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            Matcher heading = MARKDOWN_HEADING_LINE.matcher(trimmed);
            Matcher questionMatcher = QUESTION_LINE.matcher(trimmed);
            Matcher answerMatcher = ANSWER_LINE.matcher(trimmed);

            if (questionMatcher.matches()) {
                flushPair(pairs, question, answer);
                question = trimmed;
                answer.setLength(0);
            } else if (answerMatcher.matches() && question != null) {
                appendAnswer(answer, trimmed);
            } else if (heading.matches() && isQuestion(trimmed)) {
                flushPair(pairs, question, answer);
                question = trimmed;
                answer.setLength(0);
            } else if (question != null) {
                appendAnswer(answer, trimmed);
            }
        }
        flushPair(pairs, question, answer);
        return pairs;
    }

    private static final Pattern MARKDOWN_HEADING_LINE = Pattern.compile(
            "^#{1,6}\\s+(.+)$");

    private boolean isQuestion(String text) {
        return text.endsWith("?") || text.endsWith("？");
    }

    private void appendAnswer(StringBuilder answer, String line) {
        if (answer.length() > 0) {
            answer.append("\n");
        }
        answer.append(line);
    }

    private void flushPair(List<FaqPair> pairs, String question, StringBuilder answer) {
        if (question != null && !question.isBlank() && answer.length() > 0) {
            pairs.add(new FaqPair(question, answer.toString().trim()));
        }
    }

    private TextChunk toChunk(int index, String content) {
        return new TextChunk("chunk-" + index, content, index, 0, content.length(),
                estimateTokens(content));
    }

    private void validateChunkArgs(int chunkSize, int overlap) {
        if (chunkSize <= 0) {
            throw new IllegalArgumentException("chunkSize must be greater than zero");
        }
        if (overlap < 0 || overlap >= chunkSize) {
            throw new IllegalArgumentException(
                    "overlap must be between zero (inclusive) and chunkSize (exclusive)");
        }
    }

    /**
     * 估算Token数 (简化): 英文≈4字符/token, 中文≈1.5字符/token
     */
    private int estimateTokens(String text) {
        return estimateTokenCount(text);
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

    private record FaqPair(String question, String answer) {}
}
