package com.mirai.whiteboard.service;

import com.mirai.whiteboard.dto.BoardDtos.ShareCreateRequest;
import com.mirai.whiteboard.dto.BoardDtos.ShareInfo;
import com.mirai.whiteboard.dto.AiDtos.ShareViewInfo;
import com.mirai.whiteboard.entity.BoardShare;
import com.mirai.whiteboard.entity.User;
import com.mirai.whiteboard.entity.Whiteboard;
import com.mirai.whiteboard.exception.BizException;
import com.mirai.whiteboard.mapper.BoardShareMapper;
import com.mirai.whiteboard.mapper.UserMapper;
import com.mirai.whiteboard.mapper.WhiteboardMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;

/**
 * 分享链接：创建（viewer/editor + 有效期）、列表、撤销、公开访问。
 */
@Service
public class ShareService {

    private static final Logger log = LoggerFactory.getLogger(ShareService.class);
    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final BoardShareMapper shareMapper;
    private final WhiteboardMapper whiteboardMapper;
    private final UserMapper userMapper;
    private final PermissionService permissionService;

    public ShareService(BoardShareMapper shareMapper, WhiteboardMapper whiteboardMapper,
                        UserMapper userMapper, PermissionService permissionService) {
        this.shareMapper = shareMapper;
        this.whiteboardMapper = whiteboardMapper;
        this.userMapper = userMapper;
        this.permissionService = permissionService;
    }

    @Transactional
    public ShareInfo create(String boardId, Long userId, ShareCreateRequest req) {
        permissionService.requireOwner(boardId, userId);
        int days = req.expiresInDays() == null ? 0 : req.expiresInDays();
        if (days < 0 || days > 365) {
            throw BizException.badRequest("有效期需在 0（永久）到 365 天之间");
        }
        BoardShare share = new BoardShare();
        share.setShareId(UUID.randomUUID().toString().replace("-", ""));
        share.setBoardId(boardId);
        share.setRole(req.role());
        share.setCreatedBy(userId);
        share.setExpiresAt(days == 0 ? null : LocalDateTime.now().plusDays(days));
        shareMapper.insert(share);
        log.info("创建分享链接: shareId={}, boardId={}, role={}, expiresInDays={}", share.getShareId(), boardId, req.role(), days);
        return toInfo(share);
    }

    public List<ShareInfo> list(String boardId, Long userId) {
        permissionService.requireOwner(boardId, userId);
        return shareMapper.listByBoard(boardId).stream().map(this::toInfo).toList();
    }

    @Transactional
    public void revoke(String boardId, Long userId, String shareId) {
        permissionService.requireOwner(boardId, userId);
        BoardShare share = shareMapper.findByShareId(shareId);
        if (share == null || !share.getBoardId().equals(boardId)) {
            throw BizException.notFound("分享链接不存在");
        }
        shareMapper.revoke(shareId);
        log.info("撤销分享链接: shareId={}, boardId={}", shareId, boardId);
    }

    /**
     * 公开访问：校验有效性（撤销/过期），返回白板内容与角色。
     * 未登录访问永远按 viewer 返回。
     */
    public ShareViewInfo getPublic(String shareId) {
        BoardShare share = shareMapper.findByShareId(shareId);
        if (share == null) {
            throw BizException.notFound("分享链接不存在");
        }
        if (share.isRevoked()) {
            throw BizException.notFound("分享链接已被撤销");
        }
        if (share.isExpired()) {
            throw BizException.notFound("分享链接已过期");
        }
        Whiteboard board = whiteboardMapper.findById(share.getBoardId());
        if (board == null) {
            throw BizException.notFound("白板不存在");
        }
        String ownerName = null;
        if (board.getOwnerId() != null) {
            User owner = userMapper.findById(board.getOwnerId());
            ownerName = owner == null ? null : owner.getUsername();
        }
        return new ShareViewInfo(board.getBoardId(), board.getTitle(), share.getRole(),
                ownerName, board.getContent(), share.getShareId());
    }

    private ShareInfo toInfo(BoardShare share) {
        return new ShareInfo(
                share.getShareId(),
                "/share/" + share.getShareId(),
                share.getRole(),
                share.getCreatedAt() == null ? null : FMT.format(share.getCreatedAt()),
                share.getExpiresAt() == null ? null : FMT.format(share.getExpiresAt()),
                share.isRevoked(),
                share.isExpired());
    }
}
