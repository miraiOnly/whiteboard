package com.mirai.whiteboard.mapper;

import com.mirai.whiteboard.entity.BoardMember;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
public interface BoardMemberMapper {

    @Insert("INSERT INTO whiteboard_members (board_id, user_id, role) VALUES (#{boardId}, #{userId}, #{role})")
    int insert(@Param("boardId") String boardId, @Param("userId") Long userId, @Param("role") String role);

    @Update("UPDATE whiteboard_members SET role = #{role} WHERE board_id = #{boardId} AND user_id = #{userId}")
    int updateRole(@Param("boardId") String boardId, @Param("userId") Long userId, @Param("role") String role);

    @Delete("DELETE FROM whiteboard_members WHERE board_id = #{boardId} AND user_id = #{userId}")
    int delete(@Param("boardId") String boardId, @Param("userId") Long userId);

    @Select("SELECT m.id, m.board_id, m.user_id, m.role, m.created_at, u.username " +
            "FROM whiteboard_members m JOIN users u ON m.user_id = u.user_id " +
            "WHERE m.board_id = #{boardId} ORDER BY m.created_at")
    List<BoardMember> listByBoard(@Param("boardId") String boardId);

    @Select("SELECT m.role FROM whiteboard_members m WHERE m.board_id = #{boardId} AND m.user_id = #{userId}")
    String findRole(@Param("boardId") String boardId, @Param("userId") Long userId);

    @Select("SELECT COUNT(*) FROM whiteboard_members WHERE board_id = #{boardId} AND user_id = #{userId}")
    int countMember(@Param("boardId") String boardId, @Param("userId") Long userId);
}
