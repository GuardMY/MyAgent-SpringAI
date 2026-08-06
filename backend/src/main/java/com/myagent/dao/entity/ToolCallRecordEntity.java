package com.myagent.dao.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 工具调用记录（独立表，替代消息 metadata_json 中的 toolCalls 摘要）
 */
@Data
@TableName("tool_call_record")
public class ToolCallRecordEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long sessionId;

    private Long messageId;

    /** 工具调用轮次 */
    private Integer round;

    private String toolName;

    /** 调用参数（JSON 字符串），对外字段名保持 arguments */
    @TableField("arguments_json")
    private String arguments;

    /** 工具输出（含错误信息），对外字段名保持 result */
    @TableField("output_text")
    private String result;

    private Boolean success;

    private Long durationMs;

    private Boolean evidenceFound;

    private Integer resultCount;

    private Integer relevantCount;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;
}
