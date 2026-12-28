package com.mirai.whiteboard.service;

import com.mirai.whiteboard.exception.BizException;
import com.mirai.whiteboard.service.CollaborationService.JoinResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 协作服务单元测试：房间加入、广播、去重、权限、房间隔离、离开通知。
 */
class CollaborationServiceTest {

    private PermissionService permissionService;
    private CollaborationService service;

    @BeforeEach
    void setUp() throws Exception {
        permissionService = mock(PermissionService.class);
        when(permissionService.effectiveRole(anyString(), any(), any())).thenReturn("editor");
        service = new CollaborationService(permissionService, JsonMapper.builder().build());
    }

    private WebSocketSession session(String id) {
        WebSocketSession s = mock(WebSocketSession.class);
        when(s.getId()).thenReturn(id);
        when(s.isOpen()).thenReturn(true);
        return s;
    }

    private String messagesOf(WebSocketSession session) throws Exception {
        var captor = org.mockito.ArgumentCaptor.forClass(TextMessage.class);
        verify(session, atLeastOnce()).sendMessage(captor.capture());
        return captor.getAllValues().stream().map(TextMessage::getPayload).collect(Collectors.joining("\n"));
    }

    @Test
    void joinReturnsMembersAndVersion() throws Exception {
        WebSocketSession a = session("s-a");
        JoinResult r1 = service.join("b1", a, 1L, "alice", null);
        assertThat(r1.members()).hasSize(1);
        assertThat(r1.pendingOps()).isEmpty();
        assertThat(r1.version()).isZero();

        WebSocketSession b = session("s-b");
        JoinResult r2 = service.join("b1", b, 2L, "bob", null);
        assertThat(r2.members()).hasSize(2);
        // alice 收到 bob 的加入通知，bob 自己不收到 presence join
        assertThat(messagesOf(a)).contains("\"type\":\"presence\"").contains("\"action\":\"join\"");
        verify(b, never()).sendMessage(any(TextMessage.class));
    }

    @Test
    void broadcastOpSkipsSenderAndDedupesEventId() throws Exception {
        WebSocketSession a = session("s-a");
        WebSocketSession b = session("s-b");
        service.join("b1", a, 1L, "alice", null);
        service.join("b1", b, 2L, "bob", null);

        Map<String, Object> payload = Map.of("object", Map.of("id", "obj-1", "type", "rect"));
        service.broadcastOp("b1", a, "e-1", "object:added", payload);

        String bMessages = messagesOf(b);
        assertThat(bMessages).contains("\"type\":\"op\"").contains("\"eventId\":\"e-1\"").contains("\"eventType\":\"object:added\"");
        assertThat(bMessages).contains("\"username\":\"alice\"");
        // 发送者只收到 ack，不收到广播的 op
        String aMessages = messagesOf(a);
        assertThat(aMessages).contains("\"type\":\"op-ack\"").doesNotContain("\"type\":\"op\",");
        assertThat(aMessages).doesNotContain("\"eventType\":\"object:added\"");

        // 相同 eventId 重复发送不会再广播
        service.broadcastOp("b1", a, "e-1", "object:added", payload);
        verify(b, times(1)).sendMessage(any(TextMessage.class));
    }

    @Test
    void viewerCannotBroadcastOps() throws Exception {
        WebSocketSession a = session("s-a");
        when(permissionService.effectiveRole(eq("b2"), any(), any())).thenReturn("viewer");
        service.join("b2", a, 1L, "alice", null);

        assertThatThrownBy(() -> service.broadcastOp("b2", a, "e-1", "object:added", Map.of()))
                .isInstanceOf(BizException.class)
                .extracting("code").isEqualTo(403);
    }

    @Test
    void anonymousJoinsAsViewerAndCannotWrite() throws Exception {
        WebSocketSession anon = session("s-anon");
        when(permissionService.effectiveRole(eq("b3"), any(), eq("share-1"))).thenReturn("editor");
        JoinResult result = service.join("b3", anon, null, null, "share-1");
        assertThat(result.members().get(0).get("role")).isEqualTo("viewer");
        assertThat(String.valueOf(result.members().get(0).get("username"))).startsWith("游客");
        assertThatThrownBy(() -> service.broadcastOp("b3", anon, "e-1", "object:added", Map.of()))
                .isInstanceOf(BizException.class)
                .extracting("code").isEqualTo(403);
    }

    @Test
    void invalidEventTypeAndUnjoinedSessionRejected() throws Exception {
        WebSocketSession a = session("s-a");
        service.join("b1", a, 1L, "alice", null);
        assertThatThrownBy(() -> service.broadcastOp("b1", a, "e-1", "hack:event", Map.of()))
                .isInstanceOf(BizException.class)
                .extracting("code").isEqualTo(400);

        WebSocketSession stranger = session("s-x");
        assertThatThrownBy(() -> service.broadcastOp("b1", stranger, "e-2", "object:added", Map.of()))
                .isInstanceOf(BizException.class)
                .extracting("code").isEqualTo(400);

        assertThatThrownBy(() -> service.broadcastOp("b1", a, "", "object:added", Map.of()))
                .isInstanceOf(BizException.class)
                .extracting("code").isEqualTo(400);
    }

    @Test
    void roomsAreIsolatedAndLeaveNotifies() throws Exception {
        WebSocketSession a = session("s-a");
        WebSocketSession b = session("s-b");
        WebSocketSession d = session("s-d");
        service.join("b1", a, 1L, "alice", null);
        service.join("b1", b, 2L, "bob", null);
        service.join("b-room2", d, 3L, "dave", null);

        service.broadcastOp("b1", a, "e-1", "object:added", Map.of("object", Map.of("id", "x")));
        verify(d, never()).sendMessage(any(TextMessage.class));

        service.leave("b1", b);
        assertThat(messagesOf(a)).contains("\"action\":\"leave\"");
    }

    @Test
    void pendingOpsReplayAfterSaveAndOnReload() throws Exception {
        WebSocketSession a = session("s-a");
        service.join("b1", a, 1L, "alice", null);
        service.broadcastOp("b1", a, "e-1", "object:added", Map.of("object", Map.of("id", "x")));
        service.broadcastOp("b1", a, "e-2", "object:removed", Map.of("objectId", "x"));

        WebSocketSession b = session("s-b");
        JoinResult result = service.join("b1", b, 2L, "bob", null);
        assertThat(result.pendingOps()).extracting(CollaborationService.OpMessage::eventId)
                .containsExactly("e-1", "e-2");
        assertThat(result.version()).isEqualTo(2);

        // 保存后清空 pendingOps
        service.notifySaved("b1");
        WebSocketSession c = session("s-c");
        JoinResult after = service.join("b1", c, 3L, "carol", null);
        assertThat(after.pendingOps()).isEmpty();
        // 保存通知广播给房间内所有连接
        assertThat(messagesOf(a)).contains("\"action\":\"saved\"");
    }

    @Test
    void cursorBroadcastAndBoardDeleted() throws Exception {
        WebSocketSession a = session("s-a");
        WebSocketSession b = session("s-b");
        service.join("b1", a, 1L, "alice", null);
        service.join("b1", b, 2L, "bob", null);
        service.broadcastCursor("b1", a, Map.of("x", 12, "y", 34));
        assertThat(messagesOf(b)).contains("\"type\":\"cursor\"").contains("\"username\":\"alice\"");

        service.notifyDeleted("b1");
        verify(a, atLeastOnce()).close();
        verify(b, atLeastOnce()).close();
        assertThat(service.join("b1", session("s-new"), 9L, "new", null).version()).isZero();
    }
}
