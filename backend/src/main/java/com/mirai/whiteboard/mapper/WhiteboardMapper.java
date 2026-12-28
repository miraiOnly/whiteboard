package com.mirai.whiteboard.mapper;

import com.mirai.whiteboard.entity.Whiteboard;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Result;
import org.apache.ibatis.annotations.Results;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;
import java.util.Map;

@Mapper
public interface WhiteboardMapper {

    @Select("SELECT COUNT(*) FROM whiteboards")
    int countWhiteboards();

    @Select("SELECT board_id, title, owner_id, content, created_at, updated_at FROM whiteboards WHERE board_id = #{boardId}")
    @Results(id = "whiteboardMap", value = {
            @Result(column = "board_id", property = "boardId", id = true),
            @Result(column = "title", property = "title"),
            @Result(column = "owner_id", property = "ownerId"),
            @Result(column = "content", property = "content",
                    typeHandler = com.mirai.whiteboard.mapper.typehandler.JsonMapTypeHandler.class),
            @Result(column = "created_at", property = "createdAt"),
            @Result(column = "updated_at", property = "updatedAt")
    })
    Whiteboard findById(@Param("boardId") String boardId);

    @Insert("INSERT INTO whiteboards (board_id, title, owner_id, content) " +
            "VALUES (#{boardId}, #{title}, #{ownerId}, " +
            "#{content, typeHandler=com.mirai.whiteboard.mapper.typehandler.JsonMapTypeHandler})")
    int insert(Whiteboard board);

    @Update("UPDATE whiteboards SET title = #{title} WHERE board_id = #{boardId}")
    int updateTitle(@Param("boardId") String boardId, @Param("title") String title);

    @Update("UPDATE whiteboards SET " +
            "content = #{content, typeHandler=com.mirai.whiteboard.mapper.typehandler.JsonMapTypeHandler} " +
            "WHERE board_id = #{boardId}")
    int updateContent(@Param("boardId") String boardId, @Param("content") Map<String, Object> content);

    @Delete("DELETE FROM whiteboards WHERE board_id = #{boardId}")
    int delete(@Param("boardId") String boardId);

    /**
     * 当前用户参与（拥有或被授权）的白板列表，带角色。
     */
    @Select("SELECT w.board_id, w.title, w.updated_at, w.created_at, m.role " +
            "FROM whiteboards w JOIN whiteboard_members m ON w.board_id = m.board_id " +
            "WHERE m.user_id = #{userId} " +
            "ORDER BY w.updated_at DESC")
    @Results(value = {
            @Result(column = "board_id", property = "boardId", id = true),
            @Result(column = "title", property = "title"),
            @Result(column = "role", property = "role"),
            @Result(column = "created_at", property = "createdAt"),
            @Result(column = "updated_at", property = "updatedAt")
    })
    List<Whiteboard> listByUser(@Param("userId") Long userId);

    /**
     * 认领无主白板（历史数据迁移）：仅当 owner_id 为空时生效。
     */
    @Update("UPDATE whiteboards SET owner_id = #{userId} " +
            "WHERE board_id = #{boardId} AND owner_id IS NULL")
    int adopt(@Param("boardId") String boardId, @Param("userId") Long userId);
}
