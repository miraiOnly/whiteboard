package com.mirai.whiteboard.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.Map;

public class BoardDtos {

    public record BoardCreateRequest(
            @Size(max = 100, message = "标题最长 100 字符") String title) {
    }

    public record BoardRenameRequest(
            @NotBlank(message = "标题不能为空")
            @Size(max = 100, message = "标题最长 100 字符") String title) {
    }

    public record BoardContentRequest(Map<String, Object> content, String shareId) {
    }

    /** 列表项 */
    public record BoardSummary(String boardId, String title, String role, String updatedAt) {
    }

    /** 详情 */
    public record BoardDetail(String boardId, String title, String role, String ownerName,
                              Map<String, Object> content) {
    }

    public record MemberInfo(Long userId, String username, String role, String createdAt) {
    }

    public record MemberUpdateRequest(
            @NotBlank(message = "用户名不能为空") String username,
            @NotBlank(message = "角色不能为空")
            @Pattern(regexp = "^(editor|viewer)$", message = "角色只能是 editor 或 viewer") String role) {
    }

    public record ShareCreateRequest(
            @NotBlank(message = "角色不能为空")
            @Pattern(regexp = "^(viewer|editor)$", message = "角色只能是 viewer 或 editor") String role,
            Integer expiresInDays) {
    }

    public record ShareInfo(String shareId, String url, String role, String createdAt,
                            String expiresAt, boolean revoked, boolean expired) {
    }
}
