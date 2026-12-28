package com.mirai.whiteboard.service;

import com.mirai.whiteboard.entity.BoardShare;
import com.mirai.whiteboard.exception.BizException;
import com.mirai.whiteboard.mapper.BoardMemberMapper;
import com.mirai.whiteboard.mapper.BoardShareMapper;
import com.mirai.whiteboard.mapper.WhiteboardMapper;
import org.springframework.stereotype.Service;

/**
 * 权限判定：owner > editor > viewer。
 * 所有写操作的服务层都强制调用本服务，不依赖前端隐藏按钮。
 */
@Service
public class PermissionService {

    public static final String OWNER = "owner";
    public static final String EDITOR = "editor";
    public static final String VIEWER = "viewer";

    private final BoardMemberMapper memberMapper;
    private final BoardShareMapper shareMapper;
    private final WhiteboardMapper whiteboardMapper;

    public PermissionService(BoardMemberMapper memberMapper, BoardShareMapper shareMapper,
                             WhiteboardMapper whiteboardMapper) {
        this.memberMapper = memberMapper;
        this.shareMapper = shareMapper;
        this.whiteboardMapper = whiteboardMapper;
    }

    /** 成员表中的角色，未加入返回 null */
    public String memberRole(String boardId, Long userId) {
        if (userId == null) {
            return null;
        }
        return memberMapper.findRole(boardId, userId);
    }

    /** 分享链接角色（仅当链接有效），否则 null */
    public String shareRole(String boardId, String shareId) {
        if (shareId == null || shareId.isBlank()) {
            return null;
        }
        BoardShare share = shareMapper.findByShareId(shareId);
        if (share == null || !share.isActive() || !share.getBoardId().equals(boardId)) {
            return null;
        }
        return share.getRole();
    }

    /**
     * 有效角色：成员角色优先；否则看分享链接。
     * 匿名用户即使拿到 editor 分享链接，也只能 viewer（写操作必须有身份）。
     */
    public String effectiveRole(String boardId, Long userId, String shareId) {
        String memberRole = memberRole(boardId, userId);
        if (memberRole != null) {
            return memberRole;
        }
        if (userId == null) {
            return shareRole(boardId, shareId) != null ? VIEWER : null;
        }
        return shareRole(boardId, shareId);
    }

    /** 要求至少 viewer（能看） */
    public String requireViewer(String boardId, Long userId, String shareId) {
        String role = effectiveRole(boardId, userId, shareId);
        if (role == null) {
            throw BizException.notFound("白板不存在或无权访问");
        }
        return role;
    }

    /** 要求至少 editor（能编辑） */
    public String requireEditor(String boardId, Long userId, String shareId) {
        String role = requireViewer(boardId, userId, shareId);
        if (VIEWER.equals(role)) {
            throw BizException.forbidden("当前为只读权限，不能编辑白板");
        }
        return role;
    }

    /** 要求 owner */
    public void requireOwner(String boardId, Long userId) {
        if (!OWNER.equals(memberRole(boardId, userId))) {
            throw BizException.forbidden("只有白板所有者才能执行该操作");
        }
    }

    /** 校验白板存在 */
    public void requireBoardExists(String boardId) {
        if (whiteboardMapper.findById(boardId) == null) {
            throw BizException.notFound("白板不存在");
        }
    }

    public static boolean canWrite(String role) {
        return OWNER.equals(role) || EDITOR.equals(role);
    }
}
