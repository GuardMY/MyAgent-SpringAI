package com.myagent.core.memory;

import java.util.List;
import java.util.Map;

/**
 * 记忆顶层接口
 * 所有记忆层级实现此接口，支持自定义新增记忆层级、存储介质
 */
public interface BaseMemory {

    /**
     * 保存记忆
     * @param sessionId 会话ID
     * @param role 角色 (user/assistant/system)
     * @param content 记忆内容
     */
    void save(String sessionId, String role, String content);

    /**
     * 批量保存记忆
     */
    void saveAll(String sessionId, List<Map<String, String>> messages);

    /**
     * 召回记忆
     * @param sessionId 会话ID
     * @param maxTokens 最大Token限制
     * @return 记忆列表 (按权重排序)
     */
    List<MemoryEntry> recall(String sessionId, int maxTokens);

    /**
     * 遗忘记忆 (删除指定记忆)
     * @param sessionId 会话ID
     * @param entryId 记忆条目ID
     */
    void forget(String sessionId, String entryId);

    /**
     * 更新记忆权重
     * @param sessionId 会话ID
     * @param entryId 记忆条目ID
     * @param delta 权重变化量
     */
    void updateWeight(String sessionId, String entryId, double delta);

    /**
     * 清除指定会话的所有记忆
     */
    void clear(String sessionId);

    /**
     * 获取当前层级名称
     */
    String getLevelName();

    /**
     * 获取记忆存储数量 (用于监控)
     */
    int size(String sessionId);
}
