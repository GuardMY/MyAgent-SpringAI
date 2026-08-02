package com.myagent.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.myagent.dao.entity.KnowledgeChunk;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Delete;

import java.util.List;

@Mapper
public interface KnowledgeChunkMapper extends BaseMapper<KnowledgeChunk> {

    @Select("SELECT * FROM knowledge_chunk WHERE doc_id = #{docId} ORDER BY chunk_index")
    List<KnowledgeChunk> findByDocId(@Param("docId") Long docId);

    @Select("SELECT * FROM knowledge_chunk WHERE kb_id = #{kbId} ORDER BY id")
    List<KnowledgeChunk> findByKbId(@Param("kbId") Long kbId);

    @Delete("DELETE FROM knowledge_chunk WHERE doc_id = #{docId}")
    int deleteByDocId(@Param("docId") Long docId);

    @Delete("DELETE FROM knowledge_chunk WHERE kb_id = #{kbId}")
    int deleteByKbId(@Param("kbId") Long kbId);
}
