package com.mirai.whiteboard.controller;

import com.mirai.whiteboard.common.ApiResponse;
import com.mirai.whiteboard.dto.BoardDtos.BoardContentRequest;
import com.mirai.whiteboard.dto.BoardDtos.BoardCreateRequest;
import com.mirai.whiteboard.dto.BoardDtos.BoardDetail;
import com.mirai.whiteboard.dto.BoardDtos.BoardRenameRequest;
import com.mirai.whiteboard.dto.BoardDtos.BoardSummary;
import com.mirai.whiteboard.dto.BoardDtos.MemberInfo;
import com.mirai.whiteboard.dto.BoardDtos.MemberUpdateRequest;
import com.mirai.whiteboard.dto.BoardDtos.ShareCreateRequest;
import com.mirai.whiteboard.dto.BoardDtos.ShareInfo;
import com.mirai.whiteboard.security.AuthUser;
import com.mirai.whiteboard.security.SecurityUtil;
import com.mirai.whiteboard.service.MemberService;
import com.mirai.whiteboard.service.ShareService;
import com.mirai.whiteboard.service.WhiteboardService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/boards")
public class BoardController {

    private final WhiteboardService whiteboardService;
    private final ShareService shareService;
    private final MemberService memberService;

    public BoardController(WhiteboardService whiteboardService, ShareService shareService,
                           MemberService memberService) {
        this.whiteboardService = whiteboardService;
        this.shareService = shareService;
        this.memberService = memberService;
    }

    @GetMapping
    public ApiResponse<List<BoardSummary>> list() {
        return ApiResponse.ok(whiteboardService.list(SecurityUtil.currentUser().userId()));
    }

    @PostMapping
    public ApiResponse<BoardSummary> create(@Valid @RequestBody(required = false) BoardCreateRequest req) {
        AuthUser user = SecurityUtil.currentUser();
        String title = req == null ? null : req.title();
        return ApiResponse.ok(whiteboardService.create(user.userId(), title));
    }

    @GetMapping("/{boardId}")
    public ApiResponse<BoardDetail> get(@PathVariable String boardId,
                                        @RequestParam(value = "shareId", required = false) String shareId) {
        AuthUser user = SecurityUtil.currentUser();
        return ApiResponse.ok(whiteboardService.get(boardId, user.userId(), shareId));
    }

    @PutMapping("/{boardId}")
    public ApiResponse<Void> rename(@PathVariable String boardId,
                                    @Valid @RequestBody BoardRenameRequest req) {
        whiteboardService.rename(boardId, SecurityUtil.currentUser().userId(), req.title());
        return ApiResponse.ok();
    }

    @PutMapping("/{boardId}/content")
    public ApiResponse<Map<String, Object>> saveContent(@PathVariable String boardId,
                                                        @RequestBody BoardContentRequest req) {
        whiteboardService.saveContent(boardId, SecurityUtil.currentUser().userId(), req.content(), req.shareId());
        return ApiResponse.ok(Map.of("saved", true));
    }

    @DeleteMapping("/{boardId}")
    public ApiResponse<Void> delete(@PathVariable String boardId) {
        whiteboardService.delete(boardId, SecurityUtil.currentUser().userId());
        return ApiResponse.ok();
    }

    // ---------- 成员 ----------

    @GetMapping("/{boardId}/members")
    public ApiResponse<List<MemberInfo>> members(@PathVariable String boardId) {
        return ApiResponse.ok(memberService.list(boardId, SecurityUtil.currentUser().userId()));
    }

    @PutMapping("/{boardId}/members")
    public ApiResponse<MemberInfo> addMember(@PathVariable String boardId,
                                             @Valid @RequestBody MemberUpdateRequest req) {
        return ApiResponse.ok(memberService.addOrUpdate(boardId, SecurityUtil.currentUser().userId(), req));
    }

    @DeleteMapping("/{boardId}/members/{userId}")
    public ApiResponse<Void> removeMember(@PathVariable String boardId, @PathVariable Long userId) {
        memberService.remove(boardId, SecurityUtil.currentUser().userId(), userId);
        return ApiResponse.ok();
    }

    // ---------- 分享 ----------

    @PostMapping("/{boardId}/shares")
    public ApiResponse<ShareInfo> createShare(@PathVariable String boardId,
                                              @Valid @RequestBody ShareCreateRequest req) {
        return ApiResponse.ok(shareService.create(boardId, SecurityUtil.currentUser().userId(), req));
    }

    @GetMapping("/{boardId}/shares")
    public ApiResponse<List<ShareInfo>> shares(@PathVariable String boardId) {
        return ApiResponse.ok(shareService.list(boardId, SecurityUtil.currentUser().userId()));
    }

    @DeleteMapping("/{boardId}/shares/{shareId}")
    public ApiResponse<Void> revokeShare(@PathVariable String boardId, @PathVariable String shareId) {
        shareService.revoke(boardId, SecurityUtil.currentUser().userId(), shareId);
        return ApiResponse.ok();
    }
}
