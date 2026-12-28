package com.mirai.whiteboard.controller;

import com.mirai.whiteboard.common.ApiResponse;
import com.mirai.whiteboard.dto.AiDtos.ShareViewInfo;
import com.mirai.whiteboard.service.ShareService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 公开分享访问（无需登录）。匿名访问永远只有 viewer 权限。
 */
@RestController
@RequestMapping("/api/share")
public class ShareController {

    private final ShareService shareService;

    public ShareController(ShareService shareService) {
        this.shareService = shareService;
    }

    @GetMapping("/{shareId}")
    public ApiResponse<ShareViewInfo> get(@PathVariable String shareId) {
        return ApiResponse.ok(shareService.getPublic(shareId));
    }
}
