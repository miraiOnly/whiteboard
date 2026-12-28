package com.mirai.whiteboard.mapper;

import com.mirai.whiteboard.entity.BoardShare;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
public interface BoardShareMapper {

    @Insert("INSERT INTO whiteboard_shares (share_id, board_id, role, created_by, expires_at) " +
            "VALUES (#{shareId}, #{boardId}, #{role}, #{createdBy}, #{expiresAt})")
    int insert(BoardShare share);

    @Select("SELECT share_id, board_id, role, created_by, created_at, expires_at, revoked " +
            "FROM whiteboard_shares WHERE share_id = #{shareId}")
    BoardShare findByShareId(@Param("shareId") String shareId);

    @Select("SELECT share_id, board_id, role, created_by, created_at, expires_at, revoked " +
            "FROM whiteboard_shares WHERE board_id = #{boardId} ORDER BY created_at DESC")
    List<BoardShare> listByBoard(@Param("boardId") String boardId);

    @Update("UPDATE whiteboard_shares SET revoked = 1 WHERE share_id = #{shareId}")
    int revoke(@Param("shareId") String shareId);

    @Delete("DELETE FROM whiteboard_shares WHERE share_id = #{shareId}")
    int delete(@Param("shareId") String shareId);
}
