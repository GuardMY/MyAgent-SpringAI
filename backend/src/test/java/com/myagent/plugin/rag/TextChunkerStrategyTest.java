package com.myagent.plugin.rag;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TextChunkerStrategyTest {

    private final TextChunker chunker = new TextChunker();

    @Test
    void recursiveChunkKeepsSectionsUnderLimitAndSplitsLongSections() {
        String heading = "# 总则\n总则内容不超过限制。\n";
        String longSection = "## 年假细则\n" + "员工累计工作满1年不满10年的，年休假5天。".repeat(60);
        String content = heading + longSection;

        List<TextChunker.TextChunk> chunks = chunker.recursiveChunk(content, 200, 20);

        assertThat(chunks).hasSizeGreaterThan(1);
        assertThat(chunks.get(0).content()).contains("# 总则");
        assertThat(chunks.get(1).content()).contains("## 年假细则");
    }

    @Test
    void markdownChunkSplitsAtEveryHeading() {
        String content = "# 标题一\n内容一\n# 标题二\n内容二\n## 子标题\n内容三";

        List<TextChunker.TextChunk> chunks = chunker.markdownChunk(content);

        assertThat(chunks).hasSize(3);
        assertThat(chunks.get(0).content()).contains("标题一");
        assertThat(chunks.get(1).content()).contains("标题二");
        assertThat(chunks.get(2).content()).contains("子标题");
    }

    @Test
    void faqChunkKeepsQuestionAnswerPairsTogether() {
        String content = """
                Q：年假怎么计算？
                A：满1年不满10年休5天，满10年休10天。

                Q：报销需要什么发票？
                A：增值税普通发票即可。
                """;

        List<TextChunker.TextChunk> chunks = chunker.faqChunk(content, 500, 20);

        assertThat(chunks).hasSize(2);
        assertThat(chunks.get(0).content())
                .contains("Q：年假怎么计算？")
                .contains("A：满1年不满10年休5天");
        assertThat(chunks.get(1).content())
                .contains("Q：报销需要什么发票？")
                .contains("A：增值税普通发票即可");
    }

    @Test
    void faqChunkFallsBackToRecursiveWhenNoPairsAreFound() {
        String content = "普通正文段落，没有问答结构。".repeat(50);

        List<TextChunker.TextChunk> chunks = chunker.faqChunk(content, 100, 10);

        assertThat(chunks).isNotEmpty();
    }

    @Test
    void chunkRejectsUnknownStrategiesInsteadOfSilentlyFallingBack() {
        assertThatThrownBy(() -> chunker.chunk("内容", "random-strategy", 100, 10))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("未知分块策略");
    }

    @Test
    void chunkDispatchesByStrategy() {
        assertThat(chunker.chunk("第一句。第二句。", "sentence", 100, 10)).hasSize(1);
        assertThat(chunker.chunk("第一段。\n\n第二段。", "paragraph", 100, 10)).hasSize(1);
        assertThat(chunker.chunk("# 标题\n正文", "markdown", 100, 10)).hasSize(1);
    }
}
