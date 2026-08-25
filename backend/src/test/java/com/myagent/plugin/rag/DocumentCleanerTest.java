package com.myagent.plugin.rag;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class DocumentCleanerTest {

    private final DocumentCleaner cleaner = new DocumentCleaner();

    @Test
    void removesRepeatedHeaderFooterLines() {
        String content = """
                ACME 内部制度
                1. 员工年假按工龄计算。

                ACME 内部制度
                2. 报销需附发票。

                ACME 内部制度
                3. 远程办公需申请。
                """;

        String cleaned = cleaner.clean(content);

        assertThat(cleaned).doesNotContain("ACME 内部制度");
        assertThat(cleaned).contains("员工年假按工龄计算", "报销需附发票", "远程办公需申请");
    }

    @Test
    void removesPageNumbersFootersAndTocEntries() {
        String content = """
                目录
                第1章 概述 ........ 1
                第2章 流程 ........ 10

                1
                第 3 页
                Page 2
                3 / 20

                第一章 概述
                这里是正文内容。
                """;

        String cleaned = cleaner.clean(content);

        assertThat(cleaned)
                .doesNotContain("目录")
                .doesNotContain("第1章 概述 ........ 1")
                .doesNotContain("1")
                .doesNotContain("第 3 页")
                .doesNotContain("Page 2")
                .doesNotContain("3 / 20")
                .contains("第一章 概述")
                .contains("这里是正文内容");
    }

    @Test
    void preservesContentAndNormalizesBlankLines() {
        String content = "\uFEFF第一段。\n\n\n\n第二段。\r\n\r\n第三段。";

        String cleaned = cleaner.clean(content);

        assertThat(cleaned)
                .doesNotContain("\uFEFF")
                .doesNotContain("\r")
                .contains("第一段。", "第二段。", "第三段。")
                .doesNotContain("\n\n\n");
    }
}
