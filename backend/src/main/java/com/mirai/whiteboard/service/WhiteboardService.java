package com.mirai.whiteboard.service;

import com.mirai.whiteboard.dto.BoardDtos.BoardDetail;
import com.mirai.whiteboard.dto.BoardDtos.BoardSummary;
import com.mirai.whiteboard.entity.User;
import com.mirai.whiteboard.entity.Whiteboard;
import com.mirai.whiteboard.exception.BizException;
import com.mirai.whiteboard.mapper.BoardMemberMapper;
import com.mirai.whiteboard.mapper.UserMapper;
import com.mirai.whiteboard.mapper.WhiteboardMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 白板核心业务：创建、查询、重命名、保存、删除 + 所有权/权限强制校验。
 */
@Service
public class WhiteboardService {

    private static final Logger log = LoggerFactory.getLogger(WhiteboardService.class);
    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final int MAX_CONTENT_BYTES = 16 * 1024 * 1024;

    private final WhiteboardMapper whiteboardMapper;
    private final BoardMemberMapper memberMapper;
    private final UserMapper userMapper;
    private final PermissionService permissionService;
    private final CollaborationService collaborationService;

    public WhiteboardService(WhiteboardMapper whiteboardMapper, BoardMemberMapper memberMapper,
                             UserMapper userMapper, PermissionService permissionService,
                             CollaborationService collaborationService) {
        this.whiteboardMapper = whiteboardMapper;
        this.memberMapper = memberMapper;
        this.userMapper = userMapper;
        this.permissionService = permissionService;
        this.collaborationService = collaborationService;
    }

    @Transactional
    public BoardSummary create(Long userId, String title) {
        String boardId = UUID.randomUUID().toString();
        String finalTitle = title == null || title.isBlank() ? "未命名白板" : title.trim();
        Whiteboard board = new Whiteboard();
        board.setBoardId(boardId);
        board.setTitle(finalTitle);
        board.setOwnerId(userId);
        board.setContent(Map.of());
        whiteboardMapper.insert(board);
        memberMapper.insert(boardId, userId, PermissionService.OWNER);
        log.info("创建白板: boardId={}, owner={}", boardId, userId);
        return new BoardSummary(boardId, finalTitle, PermissionService.OWNER, now());
    }

    public List<BoardSummary> list(Long userId) {
        return whiteboardMapper.listByUser(userId).stream()
                .map(b -> new BoardSummary(b.getBoardId(), b.getTitle(),
                        b.getRole() == null ? "viewer" : b.getRole(),
                        b.getUpdatedAt() == null ? null : FMT.format(b.getUpdatedAt())))
                .toList();
    }

    /**
     * 获取白板详情（含画布内容）。历史无主白板被首个访问者认领。
     */
    @Transactional
    public BoardDetail get(String boardId, Long userId, String shareId) {
        Whiteboard board = whiteboardMapper.findById(boardId);
        if (board == null) {
            throw BizException.notFound("白板不存在");
        }
        // 无主白板（旧数据迁移）：首个登录用户认领
        if (board.getOwnerId() == null && userId != null) {
            int rows = whiteboardMapper.adopt(boardId, userId);
            if (rows > 0) {
                board.setOwnerId(userId);
                memberMapper.insert(boardId, userId, PermissionService.OWNER);
                log.info("认领无主白板: boardId={}, user={}", boardId, userId);
            }
        }
        String role = permissionService.requireViewer(boardId, userId, shareId);
        String ownerName = null;
        if (board.getOwnerId() != null) {
            User owner = userMapper.findById(board.getOwnerId());
            ownerName = owner == null ? null : owner.getUsername();
        }
        return new BoardDetail(boardId, board.getTitle(), role, ownerName, board.getContent());
    }

    @Transactional
    public void rename(String boardId, Long userId, String title) {
        permissionService.requireOwner(boardId, userId);
        String finalTitle = title.trim();
        whiteboardMapper.updateTitle(boardId, finalTitle);
        collaborationService.notifySaved(boardId);
        log.info("重命名白板: boardId={}, title={}", boardId, finalTitle);
    }

    /**
     * 保存画布内容（owner/editor 均可）。保存成功后清空房间待同步事件。
     */
    @Transactional
    public void saveContent(String boardId, Long userId, Map<String, Object> content, String shareId) {
        permissionService.requireEditor(boardId, userId, shareId);
        if (content == null) {
            content = Map.of();
        }
        validateContentSize(content);
        whiteboardMapper.updateContent(boardId, content);
        collaborationService.notifySaved(boardId);
        log.info("保存白板内容: boardId={}, user={}", boardId, userId);
    }

    @Transactional
    public void delete(String boardId, Long userId) {
        permissionService.requireOwner(boardId, userId);
        whiteboardMapper.delete(boardId);
        collaborationService.notifyDeleted(boardId);
        log.info("删除白板: boardId={}, user={}", boardId, userId);
    }

    private void validateContentSize(Map<String, Object> content) {
        // 粗略防滥用：JSON 序列化后大小限制 16MB
        int size = estimateSize(content);
        if (size > MAX_CONTENT_BYTES) {
            throw BizException.badRequest("画布内容过大（超过 16MB），请精简后再保存");
        }
    }

    private int estimateSize(Map<String, Object> content) {
        // 用字符串长度近似字节数（中文按 3 字节计，偏保守）
        int total = 0;
        for (Map.Entry<String, Object> e : content.entrySet()) {
            total += e.getKey().length() * 3;
            total += estimate(e.getValue());
        }
        return total;
    }

    private int estimate(Object value) {
        if (value == null) {
            return 4;
        }
        if (value instanceof String s) {
            return s.length() * 3;
        }
        if (value instanceof Number || value instanceof Boolean) {
            return 16;
        }
        if (value instanceof Map<?, ?> m) {
            int total = 16;
            for (Map.Entry<?, ?> e : m.entrySet()) {
                total += String.valueOf(e.getKey()).length() * 3 + estimate(e.getValue());
            }
            return total;
        }
        if (value instanceof Iterable<?> it) {
            int total = 16;
            for (Object o : it) {
                total += estimate(o);
            }
            return total;
        }
        return String.valueOf(value).length() * 3;
    }

    private static String now() {
        return FMT.format(java.time.LocalDateTime.now());
    }
}
