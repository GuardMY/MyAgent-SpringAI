-- Idempotent authentication migration for existing Docker MySQL volumes.
-- New installations receive the same table from db/schema.sql during MySQL init.
CREATE TABLE IF NOT EXISTS sys_user (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id VARCHAR(64) NOT NULL COMMENT '应用层稳定用户ID',
    username VARCHAR(100) NOT NULL COMMENT '登录用户名',
    password_hash VARCHAR(100) NOT NULL COMMENT 'BCrypt 密码哈希',
    nickname VARCHAR(100) DEFAULT NULL COMMENT '显示名称',
    role VARCHAR(50) NOT NULL DEFAULT 'USER' COMMENT '角色名，不含 ROLE_ 前缀',
    enabled TINYINT NOT NULL DEFAULT 1 COMMENT '是否启用',
    deleted TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除',
    create_time DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_time DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    UNIQUE INDEX uk_sys_user_user_id (user_id),
    UNIQUE INDEX uk_sys_user_username (username),
    INDEX idx_sys_user_enabled (enabled)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='应用用户';

INSERT IGNORE INTO sys_user
    (user_id, username, password_hash, nickname, role, enabled, deleted)
VALUES
    ('user_admin', 'admin', '$2a$10$AH2V4solZFscGtDjIaz1XOWQOIhQ2/iqNNdeNP880d8jdqFkl8f5G',
     '系统管理员', 'ADMIN', 1, 0);
