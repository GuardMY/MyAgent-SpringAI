package com.myagent.dao.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class KnowledgeDocumentTest {

    @Test
    void allowsSuccessfulReprocessingToClearAnExistingErrorMessage() throws NoSuchFieldException {
        TableField field = KnowledgeDocument.class.getDeclaredField("errorMsg")
                .getAnnotation(TableField.class);

        assertThat(field).isNotNull();
        assertThat(field.updateStrategy()).isEqualTo(FieldStrategy.ALWAYS);
    }
}
