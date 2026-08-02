package com.myagent.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.myagent.dao.entity.LlmProviderConfig;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * LLM 提供商配置 Mapper
 */
@Mapper
public interface LlmProviderConfigMapper extends BaseMapper<LlmProviderConfig> {

    /**
     * 查询所有启用的配置，按排序顺序排列
     */
    @Select("SELECT * FROM llm_provider_config WHERE enabled = 1 ORDER BY sort_order ASC, id ASC")
    List<LlmProviderConfig> findAllEnabled();

    /**
     * 根据 provider 名称查询
     */
    @Select("SELECT * FROM llm_provider_config WHERE provider = #{provider} AND enabled = 1 LIMIT 1")
    LlmProviderConfig findByProvider(String provider);
}
