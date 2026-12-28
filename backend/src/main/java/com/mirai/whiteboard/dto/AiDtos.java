package com.mirai.whiteboard.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.List;
import java.util.Map;

public class AiDtos {

    public record AiBoardRequest(@NotBlank(message = "boardId 不能为空") String boardId, String shareId) {
    }

    public record AiChatRequest(@NotBlank(message = "boardId 不能为空") String boardId,
                                @NotBlank(message = "消息不能为空") @Size(max = 2000, message = "消息最长 2000 字符") String message,
                                List<Map<String, String>> history,
                                String shareId) {
    }

    public record AiTopicRequest(@NotBlank(message = "boardId 不能为空") String boardId,
                                 @NotBlank(message = "主题不能为空") @Size(max = 200, message = "主题最长 200 字符") String topic,
                                 String shareId) {
    }

    public record AiGenerateRequest(
            @NotBlank(message = "boardId 不能为空") String boardId,
            @NotBlank(message = "类型不能为空")
            @Pattern(regexp = "^(sticky|flow|plan|structure)$", message = "类型只能是 sticky/flow/plan/structure") String kind,
            @NotBlank(message = "提示不能为空") @Size(max = 1000, message = "提示最长 1000 字符") String prompt,
            String shareId) {
    }

    public record AiApplyRequest(
            @NotBlank(message = "boardId 不能为空") String boardId,
            Map<String, Object> plan,
            String shareId) {
    }

    /** 分享公开信息 */
    public record ShareViewInfo(String boardId, String title, String role, String ownerName,
                                Map<String, Object> content, String shareId) {
    }
}
