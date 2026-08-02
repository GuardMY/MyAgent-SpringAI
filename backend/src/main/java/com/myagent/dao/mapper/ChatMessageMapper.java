package com.myagent.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.myagent.dao.entity.ChatMessage;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface ChatMessageMapper extends BaseMapper<ChatMessage> {

    @Select("SELECT * FROM chat_message WHERE session_id = #{sessionId} ORDER BY create_time ASC")
    List<ChatMessage> findBySessionId(@Param("sessionId") Long sessionId);

    @Select("SELECT * FROM chat_message WHERE session_id = #{sessionId} ORDER BY create_time DESC, id DESC LIMIT #{limit}")
    List<ChatMessage> findRecentBySessionId(@Param("sessionId") Long sessionId, @Param("limit") int limit);
}
