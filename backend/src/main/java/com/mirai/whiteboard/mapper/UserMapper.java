package com.mirai.whiteboard.mapper;

import com.mirai.whiteboard.entity.User;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface UserMapper {

    @Insert("INSERT INTO users (username, password_hash, email) VALUES (#{username}, #{passwordHash}, #{email})")
    @Options(useGeneratedKeys = true, keyProperty = "userId")
    int insert(User user);

    @Select("SELECT user_id, username, password_hash, email, created_at FROM users WHERE username = #{username}")
    User findByUsername(@Param("username") String username);

    @Select("SELECT user_id, username, password_hash, email, created_at FROM users WHERE user_id = #{userId}")
    User findById(@Param("userId") Long userId);

    @Select("SELECT COUNT(*) FROM users WHERE username = #{username}")
    int countByUsername(@Param("username") String username);
}
