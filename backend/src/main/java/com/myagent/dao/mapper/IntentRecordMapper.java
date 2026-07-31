package com.myagent.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.myagent.dao.entity.IntentRecord;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface IntentRecordMapper extends BaseMapper<IntentRecord> {

    @Select("SELECT * FROM intent_config WHERE enabled = 1 ORDER BY priority DESC")
    List<IntentRecord> findAllEnabled();
}
