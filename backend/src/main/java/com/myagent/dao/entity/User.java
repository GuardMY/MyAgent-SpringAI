package com.myagent.dao.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * Persistent application user.
 *
 * <p>The password column contains a one-way BCrypt hash only.  The value is
 * deliberately kept out of API DTOs and security principals.</p>
 */
@Data
@TableName("sys_user")
public class User {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** Stable public identifier used by chat sessions and memory records. */
    private String userId;

    private String username;

    @TableField(value = "password_hash", updateStrategy = FieldStrategy.ALWAYS)
    private String passwordHash;

    private String nickname;

    /** Spring Security role name without the ROLE_ prefix (for example USER). */
    private String role;

    private Boolean enabled;

    @TableLogic
    private Integer deleted;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;
}
