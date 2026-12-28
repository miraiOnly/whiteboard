package com.mirai.whiteboard.entity;

import java.time.LocalDateTime;
import java.util.Map;

/**
 * 白板实体，content 为 Fabric.js 画布 JSON（Map）。
 */
public class Whiteboard {

    private String boardId;
    private String title;
    private Long ownerId;
    private Map<String, Object> content;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    /** 联表查询时的成员角色（非表字段） */
    private String role;

    public Whiteboard() {
    }

    public Whiteboard(String boardId, String title, Long ownerId,
                      Map<String, Object> content, LocalDateTime createdAt, LocalDateTime updatedAt) {
        this.boardId = boardId;
        this.title = title;
        this.ownerId = ownerId;
        this.content = content;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
    }

    public String getBoardId() {
        return boardId;
    }

    public void setBoardId(String boardId) {
        this.boardId = boardId;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public Long getOwnerId() {
        return ownerId;
    }

    public void setOwnerId(Long ownerId) {
        this.ownerId = ownerId;
    }

    public Map<String, Object> getContent() {
        return content;
    }

    public void setContent(Map<String, Object> content) {
        this.content = content;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }

    public String getRole() {
        return role;
    }

    public void setRole(String role) {
        this.role = role;
    }
}
