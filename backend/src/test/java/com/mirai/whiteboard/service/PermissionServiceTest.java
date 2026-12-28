package com.mirai.whiteboard.service;

import com.mirai.whiteboard.entity.BoardShare;
import com.mirai.whiteboard.exception.BizException;
import com.mirai.whiteboard.mapper.BoardMemberMapper;
import com.mirai.whiteboard.mapper.BoardShareMapper;
import com.mirai.whiteboard.mapper.WhiteboardMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 权限判定单元测试：成员角色优先、分享链接授予角色、匿名只读。
 */
class PermissionServiceTest {

    private final BoardMemberMapper memberMapper = mock(BoardMemberMapper.class);
    private final BoardShareMapper shareMapper = mock(BoardShareMapper.class);
    private final WhiteboardMapper whiteboardMapper = mock(WhiteboardMapper.class);
    private PermissionService service;

    @BeforeEach
    void setUp() {
        service = new PermissionService(memberMapper, shareMapper, whiteboardMapper);
    }

    private BoardShare share(String boardId, String role, boolean revoked, boolean expired) {
        BoardShare s = new BoardShare();
        s.setShareId("share-1");
        s.setBoardId(boardId);
        s.setRole(role);
        s.setRevoked(revoked);
        if (expired) {
            s.setExpiresAt(java.time.LocalDateTime.now().minusDays(1));
        }
        return s;
    }

    @Test
    void memberRoleTakesPriorityOverShare() {
        when(memberMapper.findRole("b1", 1L)).thenReturn("owner");
        when(shareMapper.findByShareId("s1")).thenReturn(share("b1", "viewer", false, false));
        assertThat(service.effectiveRole("b1", 1L, "s1")).isEqualTo("owner");
    }

    @Test
    void nonMemberGetsShareRole() {
        when(memberMapper.findRole("b1", 2L)).thenReturn(null);
        when(shareMapper.findByShareId("s1")).thenReturn(share("b1", "editor", false, false));
        assertThat(service.effectiveRole("b1", 2L, "s1")).isEqualTo("editor");
    }

    @Test
    void anonymousNeverGetsWriteRole() {
        when(memberMapper.findRole("b1", null)).thenReturn(null);
        when(shareMapper.findByShareId("s1")).thenReturn(share("b1", "editor", false, false));
        assertThat(service.effectiveRole("b1", null, "s1")).isEqualTo("viewer");
        assertThat(service.effectiveRole("b1", null, null)).isNull();
    }

    @Test
    void revokedOrExpiredOrWrongBoardShareIsIgnored() {
        when(memberMapper.findRole("b1", 2L)).thenReturn(null);
        when(shareMapper.findByShareId("revoked")).thenReturn(share("b1", "editor", true, false));
        when(shareMapper.findByShareId("expired")).thenReturn(share("b1", "editor", false, true));
        when(shareMapper.findByShareId("other")).thenReturn(share("b2", "editor", false, false));
        assertThat(service.effectiveRole("b1", 2L, "revoked")).isNull();
        assertThat(service.effectiveRole("b1", 2L, "expired")).isNull();
        assertThat(service.effectiveRole("b1", 2L, "other")).isNull();
    }

    @Test
    void viewerCannotWriteThroughServiceGuards() {
        when(memberMapper.findRole("b1", 3L)).thenReturn("viewer");
        assertThat(service.requireViewer("b1", 3L, null)).isEqualTo("viewer");
        assertThatThrownBy(() -> service.requireEditor("b1", 3L, null))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("只读");
        assertThatThrownBy(() -> service.requireOwner("b1", 3L))
                .isInstanceOf(BizException.class);
    }

    @Test
    void noAccessGivesNotFoundToHideBoard() {
        when(memberMapper.findRole("b1", 4L)).thenReturn(null);
        when(whiteboardMapper.findById("b1")).thenReturn(new com.mirai.whiteboard.entity.Whiteboard());
        assertThatThrownBy(() -> service.requireViewer("b1", 4L, null))
                .isInstanceOf(BizException.class)
                .extracting("code").isEqualTo(404);
    }

    @Test
    void boardMissingIsNotFound() {
        when(whiteboardMapper.findById(anyString())).thenReturn(null);
        assertThatThrownBy(() -> service.requireBoardExists("missing"))
                .isInstanceOf(BizException.class)
                .extracting("code").isEqualTo(404);
    }
}
