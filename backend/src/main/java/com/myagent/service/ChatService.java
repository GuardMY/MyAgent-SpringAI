package com.myagent.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.myagent.dao.entity.ChatMessage;
import com.myagent.dao.entity.ChatSession;
import com.myagent.dao.mapper.ChatMessageMapper;
import com.myagent.dao.mapper.ChatSessionMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collections;
import java.util.List;

/**
 * 对话管理服务
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ChatService {

    private final ChatSessionMapper sessionMapper;
    private final ChatMessageMapper messageMapper;

    /**
     * 创建新会话
     */
    @Transactional
    public ChatSession createSession(String userId, String model) {
        ChatSession session = new ChatSession();
        session.setSessionName("新对话");
        session.setUserId(userId);
        session.setModel(model);
        session.setStatus("active");
        sessionMapper.insert(session);
        log.info("Session created: id={}, user={}", session.getId(), userId);
        return session;
    }

    /**
     * 获取用户会话列表
     */
    public List<ChatSession> getSessions(String userId) {
        LambdaQueryWrapper<ChatSession> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(ChatSession::getUserId, userId)
                .eq(ChatSession::getStatus, "active")
                .orderByDesc(ChatSession::getUpdateTime);
        return sessionMapper.selectList(wrapper);
    }

    /** Returns the active session metadata, or {@code null} if it was deleted/missing. */
    public ChatSession getSession(Long sessionId) {
        return sessionId == null ? null : sessionMapper.selectById(sessionId);
    }

    /** Prevent a caller from reading or mutating a session owned by another user. */
    public boolean isSessionOwnedBy(Long sessionId, String userId) {
        ChatSession session = getSession(sessionId);
        return session != null && userId != null && userId.equals(session.getUserId());
    }

    /**
     * 保存消息
     */
    public ChatMessage saveMessage(Long sessionId, String role, String content,
                                    String intentType, int tokenCount) {
        return saveMessage(sessionId, role, content, intentType, tokenCount, null);
    }

    /**
     * 保存消息（带元数据，如思考过程 reasoning）
     */
    public ChatMessage saveMessage(Long sessionId, String role, String content,
                                    String intentType, int tokenCount, String metadataJson) {
        ChatMessage message = new ChatMessage();
        message.setSessionId(sessionId);
        message.setRole(role);
        message.setContent(content);
        message.setIntentType(intentType);
        message.setTokenCount(tokenCount);
        message.setMetadataJson(metadataJson);
        messageMapper.insert(message);

        // 更新会话的最后活动时间
        ChatSession session = sessionMapper.selectById(sessionId);
        if (session != null) {
            sessionMapper.updateById(session);
        }

        return message;
    }

    /**
     * 获取会话消息列表
     */
    public List<ChatMessage> getSessionMessages(Long sessionId, int limit) {
        List<ChatMessage> messages = messageMapper.findRecentBySessionId(
                sessionId, limit > 0 ? limit : 50);
        // The mapper selects the newest rows first so LIMIT is applied before
        // truncation.  Present the selected window in conversation order to API
        // consumers (and use id as a deterministic tie-breaker in SQL).
        Collections.reverse(messages);
        return messages;
    }

    /**
     * 删除会话 (逻辑删除)
     */
    public void deleteSession(Long sessionId) {
        sessionMapper.deleteById(sessionId);
        log.info("Session deleted: id={}", sessionId);
    }
}
