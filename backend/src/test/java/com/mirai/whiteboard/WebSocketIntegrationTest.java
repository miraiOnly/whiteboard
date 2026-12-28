package com.mirai.whiteboard;

import com.mirai.whiteboard.dto.AuthDtos.RegisterRequest;
import com.mirai.whiteboard.dto.AuthDtos.UserInfo;
import com.mirai.whiteboard.dto.BoardDtos.BoardSummary;
import com.mirai.whiteboard.dto.BoardDtos.MemberUpdateRequest;
import com.mirai.whiteboard.dto.BoardDtos.ShareCreateRequest;
import com.mirai.whiteboard.service.AuthService;
import com.mirai.whiteboard.service.MemberService;
import com.mirai.whiteboard.service.ShareService;
import com.mirai.whiteboard.service.WhiteboardService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * WebSocket 传输层集成测试：真实 Tomcat（随机端口）+ 真实握手拦截器 + 真实协议消息。
 * 覆盖：JWT 握手鉴权、房间加入、广播、eventId 去重、viewer/匿名禁写、分享链接只读、
 * 房间隔离、pendingOps 补发与保存后清空。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class WebSocketIntegrationTest {

    @Value("${local.server.port}")
    private int port;

    @Autowired
    private AuthService authService;
    @Autowired
    private WhiteboardService whiteboardService;
    @Autowired
    private MemberService memberService;
    @Autowired
    private ShareService shareService;

    private final JsonMapper mapper = JsonMapper.builder().build();
    private final HttpClient http = HttpClient.newHttpClient();

    // ---------------- 测试客户端 ----------------

    static class TestClient implements WebSocket.Listener {
        final BlockingQueue<JsonNode> queue = new LinkedBlockingQueue<>();
        final JsonMapper mapper = JsonMapper.builder().build();
        final StringBuilder buffer = new StringBuilder();
        WebSocket ws;

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            buffer.append(data);
            if (last) {
                try {
                    JsonNode node = mapper.readTree(buffer.toString());
                    if (node != null) queue.offer(node);
                } catch (Exception ignored) {
                    // ignore malformed
                }
                buffer.setLength(0);
            }
            webSocket.request(1);
            return null;
        }

        void send(Map<String, Object> msg) {
            try {
                ws.sendText(mapper.writeValueAsString(msg), true).join();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        JsonNode await(Predicate<JsonNode> predicate, long timeoutMs) throws InterruptedException {
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (true) {
                long remain = deadline - System.currentTimeMillis();
                if (remain <= 0) {
                    throw new AssertionError("等待 WebSocket 消息超时");
                }
                JsonNode node = queue.poll(remain, TimeUnit.MILLISECONDS);
                if (node != null && predicate.test(node)) {
                    return node;
                }
            }
        }

        JsonNode awaitType(String type, long timeoutMs) throws InterruptedException {
            return await(n -> type.equals(n.path("type").asText()), timeoutMs);
        }

        boolean waitFor(Predicate<JsonNode> predicate, long waitMs) throws InterruptedException {
            long deadline = System.currentTimeMillis() + waitMs;
            while (true) {
                long remain = deadline - System.currentTimeMillis();
                if (remain <= 0) return false;
                JsonNode node = queue.poll(remain, TimeUnit.MILLISECONDS);
                if (node != null && predicate.test(node)) return true;
            }
        }

        void close() {
            try {
                if (ws != null) ws.sendClose(WebSocket.NORMAL_CLOSURE, "bye").join();
            } catch (Exception ignored) {
            }
        }
    }

    private TestClient connect(String token) throws Exception {
        TestClient client = new TestClient();
        String url = "ws://127.0.0.1:" + port + "/ws?token=" + URLEncoder.encode(token, StandardCharsets.UTF_8);
        client.ws = http.newWebSocketBuilder()
                .buildAsync(URI.create(url), client)
                .get(5, TimeUnit.SECONDS);
        client.awaitType("hello", 5000);
        return client;
    }

    private JsonNode join(TestClient client, String boardId, String shareId) throws Exception {
        Map<String, Object> msg = new LinkedHashMap<>();
        msg.put("type", "join");
        msg.put("boardId", boardId);
        if (shareId != null) msg.put("shareId", shareId);
        client.send(msg);
        return client.awaitType("joined", 5000);
    }

    private UserInfo register(String prefix) {
        String username = prefix + "_" + Long.toString(System.nanoTime() % 100000000L, 36);
        var resp = authService.register(new RegisterRequest(username, "Passw0rd!", null));
        return resp.user();
    }

    private Map<String, Object> opMsg(String boardId, String eventId, String eventType, Map<String, Object> payload) {
        Map<String, Object> msg = new LinkedHashMap<>();
        msg.put("type", "op");
        msg.put("boardId", boardId);
        msg.put("eventId", eventId);
        msg.put("eventType", eventType);
        msg.put("payload", payload);
        return msg;
    }

    // ---------------- 测试 ----------------

    @Test
    void broadcastDedupeViewerGuardOverRealWebSocket() throws Exception {
        UserInfo owner = register("wsint_owner");
        UserInfo editor = register("wsint_editor");
        UserInfo viewer = register("wsint_viewer");
        BoardSummary board = whiteboardService.create(owner.userId(), "WS 集成测试白板");
        String boardId = board.boardId();
        memberService.addOrUpdate(boardId, owner.userId(), new MemberUpdateRequest(editor.username(), "editor"));
        memberService.addOrUpdate(boardId, owner.userId(), new MemberUpdateRequest(viewer.username(), "viewer"));

        TestClient cOwner = connect(authService.login(new com.mirai.whiteboard.dto.AuthDtos.LoginRequest(owner.username(), "Passw0rd!")).token());
        TestClient cEditor = connect(authService.login(new com.mirai.whiteboard.dto.AuthDtos.LoginRequest(editor.username(), "Passw0rd!")).token());
        TestClient cViewer = connect(authService.login(new com.mirai.whiteboard.dto.AuthDtos.LoginRequest(viewer.username(), "Passw0rd!")).token());

        JsonNode ownerJoined = join(cOwner, boardId, null);
        assertThat(ownerJoined.path("members").size()).isEqualTo(1);
        JsonNode editorJoined = join(cEditor, boardId, null);
        assertThat(editorJoined.path("members").size()).isEqualTo(2);
        JsonNode viewerJoined = join(cViewer, boardId, null);
        assertThat(viewerJoined.path("members").size()).isEqualTo(3);

        // owner 发操作 → editor 实时收到；owner 只收到 ack
        Map<String, Object> payload = Map.of("object", Map.of("id", "obj-1", "type", "rect", "left", 10, "top", 20));
        cOwner.send(opMsg(boardId, "evt-1", "object:added", payload));
        JsonNode editorOp = cEditor.awaitType("op", 5000);
        assertThat(editorOp.path("eventId").asText()).isEqualTo("evt-1");
        assertThat(editorOp.path("username").asText()).isEqualTo(owner.username());
        assertThat(editorOp.path("payload").path("object").path("id").asText()).isEqualTo("obj-1");

        JsonNode ack = cOwner.await(n -> "op-ack".equals(n.path("type").asText()), 5000);
        assertThat(ack.path("eventId").asText()).isEqualTo("evt-1");
        // owner 不应收到自己的广播
        assertThat(cOwner.waitFor(n -> "op".equals(n.path("type").asText()) && "evt-1".equals(n.path("eventId").asText()), 500))
                .isFalse();

        // 重复 eventId 不再广播
        cOwner.send(opMsg(boardId, "evt-1", "object:added", payload));
        assertThat(cEditor.waitFor(n -> "op".equals(n.path("type").asText()) && "evt-1".equals(n.path("eventId").asText()), 500))
                .isFalse();

        // viewer 发操作被拒绝
        cViewer.send(opMsg(boardId, "evt-viewer", "object:added", Map.of("object", Map.of("id", "hack"))));
        JsonNode err = cViewer.awaitType("error", 5000);
        assertThat(err.path("code").asInt()).isEqualTo(403);
        assertThat(cEditor.waitFor(n -> "op".equals(n.path("type").asText()) && "evt-viewer".equals(n.path("eventId").asText()), 500))
                .isFalse();

        // 光标广播
        cOwner.send(Map.of("type", "cursor", "boardId", boardId, "x", 12.5, "y", 33.5));
        JsonNode cursor = cEditor.await(n -> "cursor".equals(n.path("type").asText()), 5000);
        assertThat(cursor.path("username").asText()).isEqualTo(owner.username());

        // 离开通知
        cEditor.close();
        JsonNode leave = cOwner.await(n -> "presence".equals(n.path("type").asText()) && "leave".equals(n.path("action").asText()), 5000);
        assertThat(leave.path("member").path("username").asText()).isEqualTo(editor.username());

        cOwner.close();
        cViewer.close();
    }

    @Test
    void anonymousShareViewerAndUnauthorizedJoin() throws Exception {
        UserInfo owner = register("wsint_shareowner");
        BoardSummary board = whiteboardService.create(owner.userId(), "匿名分享白板");
        String boardId = board.boardId();
        var share = shareService.create(boardId, owner.userId(), new ShareCreateRequest("viewer", null));

        // 匿名（无 Token）通过 viewer 分享链接可加入，但只读
        TestClient anon = connect("");
        JsonNode joined = join(anon, boardId, share.shareId());
        assertThat(joined.path("members").size()).isEqualTo(1);
        assertThat(joined.path("members").get(0).path("role").asText()).isEqualTo("viewer");
        assertThat(joined.path("members").get(0).path("username").asText()).startsWith("游客");
        anon.send(opMsg(boardId, "evt-anon", "object:added", Map.of()));
        JsonNode err = anon.awaitType("error", 5000);
        assertThat(err.path("code").asInt()).isEqualTo(403);
        anon.close();

        // 匿名不带 shareId 直接加入 → 404
        TestClient anon2 = connect("");
        Map<String, Object> msg = new LinkedHashMap<>();
        msg.put("type", "join");
        msg.put("boardId", boardId);
        anon2.send(msg);
        JsonNode denied = anon2.awaitType("error", 5000);
        assertThat(denied.path("code").asInt()).isEqualTo(404);
        anon2.close();

        // 已登录但非成员、无分享链接 → 404
        UserInfo stranger = register("wsint_stranger");
        TestClient cStranger = connect(authService.login(new com.mirai.whiteboard.dto.AuthDtos.LoginRequest(stranger.username(), "Passw0rd!")).token());
        cStranger.send(msg);
        JsonNode denied2 = cStranger.awaitType("error", 5000);
        assertThat(denied2.path("code").asInt()).isEqualTo(404);
        cStranger.close();
    }

    @Test
    void roomIsolationPendingOpsReplayAndClearedAfterSave() throws Exception {
        UserInfo owner = register("wsint_iso");
        String token = authService.login(new com.mirai.whiteboard.dto.AuthDtos.LoginRequest(owner.username(), "Passw0rd!")).token();
        BoardSummary board1 = whiteboardService.create(owner.userId(), "房间一");
        BoardSummary board2 = whiteboardService.create(owner.userId(), "房间二");
        String b1 = board1.boardId();
        String b2 = board2.boardId();

        TestClient c1 = connect(token);
        TestClient c2 = connect(token);
        join(c1, b1, null);
        join(c2, b2, null);

        // 房间隔离
        c1.send(opMsg(b1, "evt-iso", "object:added", Map.of("object", Map.of("id", "iso-1"))));
        c1.await(n -> "op-ack".equals(n.path("type").asText()), 5000);
        assertThat(c2.waitFor(n -> "op".equals(n.path("type").asText()), 500)).isFalse();

        // 新加入者收到 pendingOps 补发
        TestClient c3 = connect(token);
        join(c3, b1, null);
        JsonNode replay = c3.awaitType("ops", 5000);
        assertThat(replay.path("ops").size()).isGreaterThanOrEqualTo(1);
        assertThat(replay.path("ops").get(0).path("eventId").asText()).isEqualTo("evt-iso");

        // 保存后 pendingOps 清空
        whiteboardService.saveContent(b1, owner.userId(), Map.of("version", "6.9.0", "objects", List.of()), null);
        TestClient c4 = connect(token);
        join(c4, b1, null);
        assertThat(c4.waitFor(n -> "ops".equals(n.path("type").asText()), 500)).isFalse();

        c1.close();
        c2.close();
        c3.close();
        c4.close();
    }

    @Test
    void pingPongAndInvalidMessages() throws Exception {
        UserInfo owner = register("wsint_ping");
        String token = authService.login(new com.mirai.whiteboard.dto.AuthDtos.LoginRequest(owner.username(), "Passw0rd!")).token();
        TestClient client = connect(token);

        client.send(Map.of("type", "ping"));
        client.awaitType("pong", 5000);

        client.send(Map.of("type", "no-such-type"));
        JsonNode err = client.awaitType("error", 5000);
        assertThat(err.path("code").asInt()).isEqualTo(400);

        // 未加入房间就发 op → 400
        client.send(opMsg("not-joined-board", "evt-x", "object:added", Map.of()));
        JsonNode err2 = client.awaitType("error", 5000);
        assertThat(err2.path("code").asInt()).isEqualTo(400);

        client.close();
    }
}
