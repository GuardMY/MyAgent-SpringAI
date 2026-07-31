package com.myagent.core.memory;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 记忆条目
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MemoryEntry {

    /** 唯一ID */
    private String id;

    /** 会话ID */
    private String sessionId;

    /** 角色 */
    private String role;

    /** 内容 */
    private String content;

    /** 记忆层级: instant / short_term / long_term */
    private String level;

    /** 权重分数 */
    @Builder.Default
    private double weight = 1.0;

    /** 创建时间 */
    @Builder.Default
    private LocalDateTime createTime = LocalDateTime.now();

    /** 最后访问时间 */
    @Builder.Default
    private LocalDateTime lastAccessTime = LocalDateTime.now();

    /** 访问次数 */
    @Builder.Default
    private int accessCount = 0;

    /** 分类标签 */
    private String category;

    /** 预估Token数 */
    @Builder.Default
    private int estimatedTokens = 0;
}
