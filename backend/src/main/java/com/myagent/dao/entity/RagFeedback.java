package com.myagent.dao.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * RAG 用户反馈 — badcase 飞轮的数据底座。
 */
@Data
@TableName("rag_feedback")
public class RagFeedback {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String sessionId;

    private String query;

    /** true=有用，false=没用，null=未知 */
    private Boolean useful;

    private String comment;

    /** 命中的 chunk_id 列表（JSON 数组字符串） */
    private String chunkIds;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;
}
