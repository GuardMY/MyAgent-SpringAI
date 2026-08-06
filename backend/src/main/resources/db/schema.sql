-- MyAgent 数据库初始化脚本
-- 兼容 Docker MySQL init (docker-entrypoint-initdb.d) 和 Spring Boot SQL init

-- 设置字符集确保中文等 UTF-8 内容正确写入，避免备注等字段出现乱码
SET NAMES utf8mb4;

-- 用户表 (密码仅保存 BCrypt 哈希，不保存明文)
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

-- 保留原有开发环境登录账号。生产环境应在部署后修改或删除该账号。
INSERT IGNORE INTO sys_user
    (user_id, username, password_hash, nickname, role, enabled, deleted)
VALUES
    ('user_admin', 'admin', '$2a$10$AH2V4solZFscGtDjIaz1XOWQOIhQ2/iqNNdeNP880d8jdqFkl8f5G',
     '系统管理员', 'ADMIN', 1, 0);

-- 会话表
CREATE TABLE IF NOT EXISTS chat_session (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    session_name VARCHAR(255) DEFAULT '新对话' COMMENT '会话名称',
    user_id VARCHAR(64) DEFAULT 'default' COMMENT '用户ID',
    model VARCHAR(100) DEFAULT 'gpt-4o' COMMENT '使用模型',
    status VARCHAR(20) DEFAULT 'active' COMMENT '状态: active/archived',
    deleted TINYINT DEFAULT 0 COMMENT '逻辑删除',
    create_time DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_time DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    INDEX idx_user_id (user_id),
    INDEX idx_status (status),
    INDEX idx_create_time (create_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='会话表';

-- 消息表
CREATE TABLE IF NOT EXISTS chat_message (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    session_id BIGINT NOT NULL COMMENT '会话ID',
    role VARCHAR(20) NOT NULL COMMENT '角色: user/assistant/system/tool',
    content TEXT NOT NULL COMMENT '消息内容',
    token_count INT DEFAULT 0 COMMENT 'Token数量',
    intent_type VARCHAR(50) DEFAULT NULL COMMENT '意图类型',
    metadata_json TEXT DEFAULT NULL COMMENT '元数据JSON',
    create_time DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    INDEX idx_session_id (session_id),
    INDEX idx_session_created (session_id, create_time, id),
    INDEX idx_create_time (create_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='消息表';

-- 工具调用记录表 (从 chat_message.metadata_json 中拆出，支持按工具/状态/会话查询)
CREATE TABLE IF NOT EXISTS tool_call_record (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    session_id BIGINT NOT NULL COMMENT '会话ID',
    message_id BIGINT DEFAULT NULL COMMENT '关联的assistant消息ID',
    round INT NOT NULL DEFAULT 1 COMMENT '工具调用轮次',
    tool_name VARCHAR(128) NOT NULL COMMENT '工具名称',
    arguments_json MEDIUMTEXT NOT NULL COMMENT '调用参数JSON',
    output_text MEDIUMTEXT DEFAULT NULL COMMENT '工具输出（含错误信息）',
    success TINYINT NOT NULL DEFAULT 1 COMMENT '是否成功',
    duration_ms BIGINT NOT NULL DEFAULT 0 COMMENT '执行耗时(毫秒)',
    evidence_found TINYINT DEFAULT NULL COMMENT '检索证据是否充分',
    result_count INT DEFAULT NULL COMMENT '检索结果数',
    relevant_count INT DEFAULT NULL COMMENT '相关结果数',
    create_time DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_time DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    INDEX idx_session_id (session_id),
    INDEX idx_message_id (message_id),
    INDEX idx_tool_name (tool_name),
    INDEX idx_success (success),
    INDEX idx_create_time (create_time),
    CONSTRAINT fk_tool_call_record_session FOREIGN KEY (session_id) REFERENCES chat_session(id) ON DELETE CASCADE,
    CONSTRAINT fk_tool_call_record_message FOREIGN KEY (message_id) REFERENCES chat_message(id) ON DELETE SET NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='工具调用记录表';

-- 长期记忆表
CREATE TABLE IF NOT EXISTS long_term_memory (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id VARCHAR(64) NOT NULL DEFAULT 'default' COMMENT '用户ID',
    memory_key VARCHAR(255) NOT NULL COMMENT '记忆键',
    content TEXT NOT NULL COMMENT '记忆内容',
    category VARCHAR(50) DEFAULT 'general' COMMENT '分类: preference/knowledge/task/interaction',
    weight DOUBLE DEFAULT 1.0 COMMENT '记忆权重',
    access_count INT DEFAULT 0 COMMENT '访问次数',
    archived TINYINT DEFAULT 0 COMMENT '归档标记',
    deleted TINYINT DEFAULT 0 COMMENT '逻辑删除',
    create_time DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    last_access_time DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '最后访问时间',
    update_time DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    INDEX idx_user_id (user_id),
    INDEX idx_category (category),
    INDEX idx_weight (weight),
    INDEX idx_last_access (last_access_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='长期记忆表';

-- 意图配置表
CREATE TABLE IF NOT EXISTS intent_config (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    intent_type VARCHAR(50) NOT NULL COMMENT '意图类型: CHAT/TOOL_CALL/TASK_PLAN/KNOWLEDGE_QUERY/RAG_SEARCH',
    name VARCHAR(100) NOT NULL COMMENT '意图名称',
    description VARCHAR(500) DEFAULT NULL COMMENT '意图描述',
    keywords TEXT DEFAULT NULL COMMENT '关键词JSON数组',
    patterns TEXT DEFAULT NULL COMMENT '正则表达式JSON数组',
    priority INT DEFAULT 0 COMMENT '优先级(越大越高)',
    enabled TINYINT DEFAULT 1 COMMENT '是否启用',
    requires_llm TINYINT DEFAULT 0 COMMENT '是否需要LLM识别',
    create_time DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_time DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    INDEX idx_type (intent_type),
    INDEX idx_enabled (enabled)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='意图配置表';

-- 任务执行日志表
CREATE TABLE IF NOT EXISTS task_execution_log (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    session_id BIGINT NOT NULL COMMENT '会话ID',
    message_id BIGINT DEFAULT NULL COMMENT '消息ID',
    original_query TEXT NOT NULL COMMENT '原始查询',
    plan_json TEXT DEFAULT NULL COMMENT '任务计划JSON',
    status VARCHAR(20) DEFAULT 'running' COMMENT '状态: running/success/failed/cancelled',
    result TEXT DEFAULT NULL COMMENT '执行结果',
    duration_ms BIGINT DEFAULT 0 COMMENT '执行耗时(毫秒)',
    error_msg TEXT DEFAULT NULL COMMENT '错误信息',
    create_time DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    INDEX idx_session_id (session_id),
    INDEX idx_status (status),
    INDEX idx_create_time (create_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='任务执行日志表';

-- 知识库表
CREATE TABLE IF NOT EXISTS knowledge_base (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(255) NOT NULL COMMENT '知识库名称',
    description TEXT DEFAULT NULL COMMENT '描述',
    embedding_model VARCHAR(100) DEFAULT 'text-embedding-3-small' COMMENT '嵌入模型',
    chunk_size INT DEFAULT 500 COMMENT '默认分块大小',
    chunk_overlap INT DEFAULT 50 COMMENT '默认分块重叠',
    doc_count INT DEFAULT 0 COMMENT '文档数量',
    chunk_count INT DEFAULT 0 COMMENT '分块总数',
    deleted TINYINT DEFAULT 0 COMMENT '逻辑删除',
    create_time DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_time DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    INDEX idx_name (name),
    INDEX idx_deleted (deleted)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='知识库表';

-- 知识文档表
CREATE TABLE IF NOT EXISTS knowledge_document (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    kb_id BIGINT NOT NULL COMMENT '知识库ID',
    title VARCHAR(500) NOT NULL COMMENT '文档标题',
    file_name VARCHAR(500) DEFAULT NULL COMMENT '原始文件名',
    file_type VARCHAR(50) DEFAULT 'text' COMMENT '文档类型: text/markdown/pdf/docx',
    content LONGTEXT DEFAULT NULL COMMENT '原始内容',
    source_type VARCHAR(50) DEFAULT 'manual' COMMENT '来源: manual/upload/import',
    status VARCHAR(20) DEFAULT 'pending' COMMENT '状态: pending/processing/completed/failed',
    chunk_count INT DEFAULT 0 COMMENT '分块数量',
    error_msg TEXT DEFAULT NULL COMMENT '错误信息',
    deleted TINYINT DEFAULT 0 COMMENT '逻辑删除',
    create_time DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_time DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    INDEX idx_kb_id (kb_id),
    INDEX idx_status (status),
    INDEX idx_deleted (deleted)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='知识文档表';

-- 文档分块表 (存储分块元数据，向量存储在所选向量数据库)
CREATE TABLE IF NOT EXISTS knowledge_chunk (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    doc_id BIGINT NOT NULL COMMENT '文档ID',
    kb_id BIGINT NOT NULL COMMENT '知识库ID',
    chunk_index INT NOT NULL COMMENT '分块序号',
    content TEXT NOT NULL COMMENT '分块内容',
    vector_id VARCHAR(255) NOT NULL COMMENT '向量数据库记录ID',
    token_count INT DEFAULT 0 COMMENT 'Token估算数',
    create_time DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    INDEX idx_doc_id (doc_id),
    INDEX idx_kb_id (kb_id),
    INDEX idx_vector_id (vector_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='文档分块表';

-- LLM 提供商配置表 (v0.1.3: 支持前端动态管理 LLM 配置)
CREATE TABLE IF NOT EXISTS llm_provider_config (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    provider VARCHAR(50) NOT NULL COMMENT '提供商名称 (唯一标识)',
    api_key VARCHAR(512) DEFAULT NULL COMMENT 'API Key',
    base_url VARCHAR(500) NOT NULL COMMENT 'API Base URL',
    model VARCHAR(100) NOT NULL COMMENT '模型名称',
    enabled TINYINT DEFAULT 1 COMMENT '是否启用',
    preset TINYINT DEFAULT 0 COMMENT '是否为预置配置 (预置不可删除)',
    sort_order INT DEFAULT 0 COMMENT '排序顺序',
    remark VARCHAR(255) DEFAULT NULL COMMENT '备注描述',
    create_time DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_time DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    UNIQUE INDEX idx_provider (provider),
    INDEX idx_enabled (enabled)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='LLM提供商配置表';

-- 插入默认 LLM 配置 (仅预置 DeepSeek)
INSERT IGNORE INTO llm_provider_config (provider, api_key, base_url, model, enabled, preset, sort_order, remark) VALUES
('deepseek', 'sk-your-deepseek-api-key', 'https://api.deepseek.com', 'deepseek-chat', 1, 1, 0, 'DeepSeek 默认配置');

-- 插入默认意图配置
INSERT IGNORE INTO intent_config (intent_type, name, description, keywords, priority, enabled, requires_llm) VALUES
('CHAT', '闲聊问答', '日常对话、闲聊', '["你好","嗨","在吗","怎么样","聊天","hello","hi"]', 10, 1, 0),
('KNOWLEDGE_QUERY', '知识查询', '询问知识、概念、定义', '["什么是","怎么","如何","解释","定义","介绍","为什么","说明"]', 8, 1, 1),
('TASK_PLAN', '任务规划', '需要多步骤完成的复杂任务', '["分析","比较","总结","规划","整理","对比","评估","方案"]', 6, 1, 1),
('TOOL_CALL', '工具调用', '需要调用外部工具', '["计算","查询天气","搜索","翻译","转换","生成代码"]', 4, 1, 1),
('RAG_SEARCH', '文档检索', '需要检索知识库文档', '["根据文档","查资料","文档中","按照手册"]', 2, 1, 1);
