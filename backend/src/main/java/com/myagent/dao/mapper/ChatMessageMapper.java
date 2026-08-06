package com.myagent.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.myagent.dao.entity.ChatMessage;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface ChatMessageMapper extends BaseMapper<ChatMessage> {

    @Select("SELECT m.* FROM chat_message m JOIN chat_session s ON s.id = m.session_id " +
            "WHERE m.session_id = #{sessionId} AND s.deleted = 0 ORDER BY m.create_time ASC, m.id ASC")
    List<ChatMessage> findBySessionId(@Param("sessionId") Long sessionId);

    @Select("SELECT m.* FROM chat_message m JOIN chat_session s ON s.id = m.session_id " +
            "WHERE m.session_id = #{sessionId} AND s.deleted = 0 " +
            "ORDER BY m.create_time DESC, m.id DESC LIMIT #{limit}")
    List<ChatMessage> findRecentBySessionId(@Param("sessionId") Long sessionId, @Param("limit") int limit);

    @Select("SELECT COUNT(*) FROM chat_message m JOIN chat_session s ON s.id = m.session_id " +
            "WHERE m.session_id = #{sessionId} AND s.deleted = 0")
    long countBySessionId(@Param("sessionId") Long sessionId);

    @Delete("DELETE FROM chat_message WHERE session_id = #{sessionId}")
    int deleteBySessionId(@Param("sessionId") Long sessionId);

    @Delete("DELETE FROM chat_message WHERE session_id = #{sessionId} AND id = #{messageId}")
    int deleteBySessionIdAndId(@Param("sessionId") Long sessionId, @Param("messageId") Long messageId);
}
