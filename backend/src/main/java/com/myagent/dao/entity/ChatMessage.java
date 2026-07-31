package com.myagent.dao.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 消息实体
 */
@Data
@TableName("chat_message")
public class ChatMessage {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long sessionId;

    /** user / assistant / system / tool */
    private String role;

    private String content;

    private Integer tokenCount;

    private String intentType;

    private String metadataJson;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;
}
