package com.mirai.whiteboard.service;

import com.mirai.whiteboard.dto.BoardDtos.MemberInfo;
import com.mirai.whiteboard.dto.BoardDtos.MemberUpdateRequest;
import com.mirai.whiteboard.entity.BoardMember;
import com.mirai.whiteboard.entity.User;
import com.mirai.whiteboard.exception.BizException;
import com.mirai.whiteboard.mapper.BoardMemberMapper;
import com.mirai.whiteboard.mapper.UserMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * 白板成员管理（owner 专用）：添加/修改/移除 editor 与 viewer。
 */
@Service
public class MemberService {

    private static final Logger log = LoggerFactory.getLogger(MemberService.class);
    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final BoardMemberMapper memberMapper;
    private final UserMapper userMapper;
    private final PermissionService permissionService;

    public MemberService(BoardMemberMapper memberMapper, UserMapper userMapper,
                         PermissionService permissionService) {
        this.memberMapper = memberMapper;
        this.userMapper = userMapper;
        this.permissionService = permissionService;
    }

    public List<MemberInfo> list(String boardId, Long userId) {
        // 任何成员都能查看成员列表，方便协作
        permissionService.requireViewer(boardId, userId, null);
        return memberMapper.listByBoard(boardId).stream()
                .map(m -> new MemberInfo(m.getUserId(), m.getUsername(), m.getRole(),
                        m.getCreatedAt() == null ? null : FMT.format(m.getCreatedAt())))
                .toList();
    }

    @Transactional
    public MemberInfo addOrUpdate(String boardId, Long userId, MemberUpdateRequest req) {
        permissionService.requireOwner(boardId, userId);
        User target = userMapper.findByUsername(req.username().trim());
        if (target == null) {
            throw BizException.notFound("用户不存在：" + req.username());
        }
        if (target.getUserId().equals(userId)) {
            throw BizException.badRequest("不能修改自己的所有者角色");
        }
        if (memberMapper.countMember(boardId, target.getUserId()) > 0) {
            memberMapper.updateRole(boardId, target.getUserId(), req.role());
        } else {
            memberMapper.insert(boardId, target.getUserId(), req.role());
        }
        log.info("设置成员角色: boardId={}, user={}, role={}", boardId, target.getUsername(), req.role());
        return new MemberInfo(target.getUserId(), target.getUsername(), req.role(), null);
    }

    @Transactional
    public void remove(String boardId, Long userId, Long memberUserId) {
        permissionService.requireOwner(boardId, userId);
        if (memberUserId.equals(userId)) {
            throw BizException.badRequest("不能移除所有者本人");
        }
        String role = memberMapper.findRole(boardId, memberUserId);
        if (role == null) {
            throw BizException.notFound("该成员不在白板中");
        }
        if (PermissionService.OWNER.equals(role)) {
            throw BizException.badRequest("不能移除所有者");
        }
        memberMapper.delete(boardId, memberUserId);
        log.info("移除成员: boardId={}, user={}", boardId, memberUserId);
    }
}
