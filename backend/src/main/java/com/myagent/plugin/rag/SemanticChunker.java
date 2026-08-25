package com.myagent.plugin.rag;

import com.myagent.plugin.rag.TextChunker.TextChunk;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 语义分块 — 基于相邻句子 embedding 相似度切分。
 *
 * 适合长业务文档/报告：先按句子拆开，批量计算 embedding，
 * 在尺寸允许的窗口内优先选相似度最低的边界切开，避免把一个逻辑块拆成两半。
 * 句子超过 chunkSize 时退回字符级硬切，保证前进。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SemanticChunker {

    private final TextChunker textChunker;
    private final EmbeddingService embeddingService;

    public List<TextChunk> chunk(String text, int chunkSize, int overlap) {
        if (chunkSize <= 0) {
            throw new IllegalArgumentException("chunkSize must be greater than zero");
        }
        if (overlap < 0 || overlap >= chunkSize) {
            throw new IllegalArgumentException(
                    "overlap must be between zero (inclusive) and chunkSize (exclusive)");
        }
        if (text == null || text.isBlank()) {
            return List.of();
        }
        String trimmed = text.trim();
        if (trimmed.length() <= chunkSize) {
            return List.of(new TextChunk("chunk-0", trimmed, 0, 0,
                    trimmed.length(), TextChunker.estimateTokenCount(trimmed)));
        }

        List<String> sentences = TextChunker.splitSentences(trimmed);
        if (sentences.size() <= 1) {
            return textChunker.fixedSizeChunk(trimmed, chunkSize, overlap);
        }

        float[][] vectors = embedBatch(sentences);
        double[] boundaryScores = new double[sentences.size() - 1];
        for (int i = 0; i < boundaryScores.length; i++) {
            boundaryScores[i] = EmbeddingService.cosineSimilarity(vectors[i], vectors[i + 1]);
        }

        List<String> segments = splitBySemanticBoundaries(sentences, boundaryScores, chunkSize);
        List<TextChunk> chunks = new ArrayList<>();
        int index = 0;
        for (String segment : segments) {
            if (segment.length() <= chunkSize) {
                chunks.add(toChunk(index++, segment));
            } else {
                for (TextChunk sub : textChunker.fixedSizeChunk(segment, chunkSize, overlap)) {
                    chunks.add(new TextChunk("chunk-" + index, sub.content(), index,
                            0, sub.content().length(), sub.estimatedTokens()));
                    index++;
                }
            }
        }
        return applyOverlap(chunks, overlap);
    }

    private List<String> splitBySemanticBoundaries(List<String> sentences,
                                                   double[] boundaryScores, int chunkSize) {
        List<String> segments = new ArrayList<>();
        int[] prefixChars = prefixLengths(sentences);
        int minChars = Math.max(1, chunkSize / 3);
        int start = 0;

        while (start < sentences.size()) {
            int end = start;
            int length = 0;
            while (end < sentences.size()) {
                int nextLength = length + sentences.get(end).length() + 1;
                if (length >= minChars && nextLength > chunkSize) {
                    break;
                }
                length = nextLength;
                end++;
            }
            if (end >= sentences.size()) {
                segments.add(join(sentences, start, sentences.size()));
                break;
            }

            int cut = findLowestSimilarityBoundary(start, end, sentences, boundaryScores,
                    prefixChars, chunkSize, minChars);
            if (cut <= start) {
                // 窗口内找不到合格边界：单句过长则硬切，否则至少前进一句
                if (sentences.get(start).length() > chunkSize) {
                    segments.add(sentences.get(start));
                    start++;
                } else {
                    cut = Math.min(end, start + 1);
                    segments.add(join(sentences, start, cut));
                    start = cut;
                }
                continue;
            }
            segments.add(join(sentences, start, cut));
            start = cut;
        }
        return segments;
    }

    private int findLowestSimilarityBoundary(int start, int end, List<String> sentences,
                                             double[] boundaryScores, int[] prefixChars,
                                             int chunkSize, int minChars) {
        int bestCut = -1;
        double bestScore = Double.MAX_VALUE;
        for (int cut = start + 1; cut <= end; cut++) {
            int leftLength = prefixChars[cut] - prefixChars[start];
            int rightLength = prefixChars[sentences.size()] - prefixChars[cut];
            if (leftLength < minChars || leftLength > chunkSize
                    || (rightLength < minChars && rightLength > 0)) {
                continue;
            }
            double boundaryScore = boundaryScores[cut - 1];
            if (boundaryScore < bestScore) {
                bestScore = boundaryScore;
                bestCut = cut;
            }
        }
        return bestCut;
    }

    private int[] prefixLengths(List<String> sentences) {
        int[] prefix = new int[sentences.size() + 1];
        for (int i = 0; i < sentences.size(); i++) {
            prefix[i + 1] = prefix[i] + sentences.get(i).length() + 1;
        }
        return prefix;
    }

    private String join(List<String> sentences, int from, int to) {
        StringBuilder builder = new StringBuilder();
        for (int i = from; i < to; i++) {
            if (builder.length() > 0) {
                builder.append('\n');
            }
            builder.append(sentences.get(i));
        }
        return builder.toString();
    }

    private List<TextChunk> applyOverlap(List<TextChunk> chunks, int overlap) {
        if (overlap <= 0 || chunks.size() <= 1) {
            return chunks;
        }
        List<TextChunk> overlapped = new ArrayList<>();
        for (int i = 0; i < chunks.size(); i++) {
            TextChunk chunk = chunks.get(i);
            if (i == 0) {
                overlapped.add(chunk);
                continue;
            }
            String previous = chunks.get(i - 1).content();
            int tailStart = Math.max(0, previous.length() - overlap);
            String content = previous.substring(tailStart) + chunk.content();
            overlapped.add(new TextChunk(chunk.id(), content, chunk.index(),
                    0, content.length(), TextChunker.estimateTokenCount(content)));
        }
        return overlapped;
    }

    private float[][] embedBatch(List<String> sentences) {
        List<float[]> vectors = embeddingService.embedBatch(sentences);
        if (vectors == null || vectors.size() != sentences.size()) {
            throw new IllegalStateException("Semantic chunking embedding count mismatch");
        }
        return vectors.toArray(new float[0][]);
    }

    private TextChunk toChunk(int index, String content) {
        return new TextChunk("chunk-" + index, content, index, 0,
                content.length(), TextChunker.estimateTokenCount(content));
    }
}
