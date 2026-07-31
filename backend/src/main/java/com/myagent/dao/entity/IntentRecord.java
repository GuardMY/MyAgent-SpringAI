package com.myagent.dao.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 意图配置实体
 */
@Data
@TableName("intent_config")
public class IntentRecord {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String intentType;

    private String name;

    private String description;

    /** JSON数组格式的关键词 */
    private String keywords;

    /** JSON数组格式的正则表达式 */
    private String patterns;

    private Integer priority;

    private Integer enabled;

    private Integer requiresLlm;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;
}
