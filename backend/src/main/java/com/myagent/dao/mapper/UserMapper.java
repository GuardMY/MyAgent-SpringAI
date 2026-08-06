package com.myagent.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.myagent.dao.entity.User;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** Mapper for application users. */
@Mapper
public interface UserMapper extends BaseMapper<User> {

    @Select("SELECT * FROM sys_user WHERE username = #{username} AND deleted = 0 LIMIT 1")
    User findByUsername(@Param("username") String username);

    @Select("SELECT * FROM sys_user WHERE user_id = #{userId} AND deleted = 0 LIMIT 1")
    User findByUserId(@Param("userId") String userId);
}
