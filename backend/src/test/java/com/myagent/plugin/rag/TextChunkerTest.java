package com.myagent.plugin.rag;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class TextChunkerTest {

    private final TextChunker chunker = new TextChunker();

    @Test
    void createsOneChunkForContentShorterThanChunkSize() {
        List<TextChunker.TextChunk> chunks = chunker.fixedSizeChunk("short RAG content", 500, 50);

        assertEquals(1, chunks.size());
        assertEquals("short RAG content", chunks.get(0).content());
    }

    @Test
    void advancesAfterTheFinalOverlappedChunk() {
        String content = "x".repeat(550);

        List<TextChunker.TextChunk> chunks = chunker.fixedSizeChunk(content, 500, 50);

        assertEquals(2, chunks.size());
        assertEquals(0, chunks.get(0).startOffset());
        assertEquals(450, chunks.get(1).startOffset());
        assertEquals(content.length(), chunks.get(1).endOffset());
    }

    @Test
    void rejectsInvalidChunkingArguments() {
        assertThrows(IllegalArgumentException.class,
                () -> chunker.fixedSizeChunk("content", 0, 0));
        assertThrows(IllegalArgumentException.class,
                () -> chunker.fixedSizeChunk("content", 100, 100));
    }
}
