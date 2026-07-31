package com.myagent.dao.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 长期记忆实体 (对应 long_term_memory 表)
 */
@Data
@TableName("long_term_memory")
public class LongTermMemoryEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String userId;

    private String memoryKey;

    private String content;

    /** 分类: preference/knowledge/task/interaction */
    private String category;

    /** 记忆权重 */
    private Double weight;

    private Integer accessCount;

    /** 归档标记 */
    private Integer archived;

    @TableLogic
    private Integer deleted;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    private LocalDateTime lastAccessTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;
}
