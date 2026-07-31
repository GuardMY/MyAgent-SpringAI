package com.myagent.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.myagent.dao.entity.LongTermMemoryEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
public interface LongTermMemoryMapper extends BaseMapper<LongTermMemoryEntity> {

    @Select("SELECT * FROM long_term_memory WHERE user_id = #{userId} AND archived = 0 AND deleted = 0 " +
            "ORDER BY weight DESC LIMIT #{limit}")
    List<LongTermMemoryEntity> findTopWeightMemories(@Param("userId") String userId, @Param("limit") int limit);

    @Select("SELECT * FROM long_term_memory WHERE user_id = #{userId} AND archived = 0 AND deleted = 0 " +
            "AND last_access_time < #{threshold} ORDER BY weight ASC LIMIT #{limit}")
    List<LongTermMemoryEntity> findLowWeightStaleMemories(@Param("userId") String userId,
                                                           @Param("threshold") java.time.LocalDateTime threshold,
                                                           @Param("limit") int limit);

    @Update("UPDATE long_term_memory SET access_count = access_count + 1, " +
            "last_access_time = NOW() WHERE id = #{id}")
    void incrementAccessCount(@Param("id") Long id);

    @Select("SELECT * FROM long_term_memory WHERE user_id = #{userId} AND archived = 0 AND deleted = 0 " +
            "AND category = #{category} ORDER BY create_time DESC")
    List<LongTermMemoryEntity> findByCategory(@Param("userId") String userId, @Param("category") String category);
}
