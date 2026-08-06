package com.myagent.dao.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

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

    /** 关联的工具调用记录（非表字段，API 返回时由 ChatService 填充） */
    @TableField(exist = false)
    private List<ToolCallRecordEntity> toolCalls;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;
}
