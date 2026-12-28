package com.mirai.whiteboard.controller;

import com.mirai.whiteboard.common.ApiResponse;
import com.mirai.whiteboard.dto.BoardDtos.BoardDetail;
import com.mirai.whiteboard.dto.BoardDtos.BoardSummary;
import com.mirai.whiteboard.dto.BoardDtos.ShareCreateRequest;
import com.mirai.whiteboard.dto.BoardDtos.ShareInfo;
import com.mirai.whiteboard.mapper.WhiteboardMapper;
import com.mirai.whiteboard.security.AuthUser;
import com.mirai.whiteboard.security.SecurityUtil;
import com.mirai.whiteboard.service.ShareService;
import com.mirai.whiteboard.service.WhiteboardService;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 兼容旧版前端/脚本的路径（/api/whiteboard*），内部全部走新服务与权限校验。
 * 新前端请使用 /api/boards/*。
 */
@RestController
public class LegacyWhiteboardController {

    private final WhiteboardService whiteboardService;
    private final ShareService shareService;
    private final WhiteboardMapper whiteboardMapper;

    public LegacyWhiteboardController(WhiteboardService whiteboardService, ShareService shareService,
                                      WhiteboardMapper whiteboardMapper) {
        this.whiteboardService = whiteboardService;
        this.shareService = shareService;
        this.whiteboardMapper = whiteboardMapper;
    }

    @GetMapping("/api/whiteboards")
    public ApiResponse<List<BoardSummary>> getWhiteboards() {
        return ApiResponse.ok(whiteboardService.list(SecurityUtil.currentUser().userId()));
    }

    @GetMapping("/api/whiteboard")
    public ApiResponse<BoardDetail> getWhiteboard(@RequestParam("id") String boardId) {
        AuthUser user = SecurityUtil.currentUser();
        return ApiResponse.ok(whiteboardService.get(boardId, user.userId(), null));
    }

    @PostMapping("/api/whiteboard/new")
    public ApiResponse<Map<String, Object>> createWhiteboard(@RequestBody(required = false) Map<String, Object> body) {
        AuthUser user = SecurityUtil.currentUser();
        String title = body == null || body.get("title") == null ? null : String.valueOf(body.get("title"));
        BoardSummary summary = whiteboardService.create(user.userId(), title);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", true);
        result.put("boardId", summary.boardId());
        return ApiResponse.ok(result);
    }

    @PostMapping("/api/whiteboard/save")
    @SuppressWarnings("unchecked")
    public ApiResponse<Map<String, Object>> saveWhiteboard(@RequestBody Map<String, Object> body) {
        AuthUser user = SecurityUtil.currentUser();
        String boardId = body.get("boardId") == null ? null : String.valueOf(body.get("boardId"));
        if (boardId == null || boardId.isBlank()) {
            throw com.mirai.whiteboard.exception.BizException.badRequest("缺少 boardId");
        }
        if (body.containsKey("title") && body.get("title") != null) {
            try {
                whiteboardService.rename(boardId, user.userId(), String.valueOf(body.get("title")));
            } catch (com.mirai.whiteboard.exception.BizException e) {
                // 非所有者只允许保存内容，不允许改标题；忽略标题更新错误
                if (e.getCode() != 403) {
                    throw e;
                }
            }
        }
        Object content = body.get("content");
        whiteboardService.saveContent(boardId, user.userId(),
                content instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of(), null);
        return ApiResponse.ok(Map.of("success", true));
    }

    @DeleteMapping("/api/whiteboard/{boardId}")
    public ApiResponse<Map<String, Object>> deleteWhiteboard(@PathVariable("boardId") String boardId) {
        whiteboardService.delete(boardId, SecurityUtil.currentUser().userId());
        return ApiResponse.ok(Map.of("success", true));
    }

    @GetMapping("/api/whiteboard/generate-share")
    public ApiResponse<Map<String, Object>> generateShare(@RequestParam("boardId") String boardId) {
        ShareInfo info = shareService.create(boardId, SecurityUtil.currentUser().userId(),
                new ShareCreateRequest("viewer", null));
        return ApiResponse.ok(Map.of("shareId", info.shareId()));
    }

    @GetMapping("/api/whiteboard/get-by-share")
    public ApiResponse<Map<String, Object>> getWhiteboardByShare(@RequestParam("shareId") String shareId) {
        var share = shareService.getPublic(shareId);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("title", share.title());
        result.put("content", share.content());
        result.put("boardId", share.boardId());
        result.put("role", share.role());
        return ApiResponse.ok(result);
    }

    @GetMapping("/api/test/database")
    public ApiResponse<Integer> testDatabase() {
        return ApiResponse.ok(whiteboardMapper.countWhiteboards());
    }
}
