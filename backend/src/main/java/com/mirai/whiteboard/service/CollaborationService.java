package com.mirai.whiteboard.service;

import com.mirai.whiteboard.exception.BizException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 实时协作核心：白板房间管理、事件广播、事件去重、在线成员。
 *
 * 设计要点：
 * - 每个白板一个房间（BoardRoom），房间空闲即销毁；
 * - 操作事件按 eventId 去重（客户端重发/重连不会重复应用）；
 * - 房间保留自上次保存以来的待同步事件（pendingOps，最多 500 条），
 *   客户端重连时先重新拉取 HTTP 全量状态，再重放 pendingOps，状态即可收敛；
 * - 保存白板时清空 pendingOps（全量状态已落库，重连走 HTTP）；
 * - 发送者不会收到自己的广播（发 ack），viewer 不允许发送操作事件。
 */
@Service
public class CollaborationService {

    private static final Logger log = LoggerFactory.getLogger(CollaborationService.class);

    public static final Set<String> ALLOWED_EVENT_TYPES = Set.of(
            "object:added", "object:modified", "object:removed", "canvas:cleared");

    private static final int MAX_PENDING_OPS = 500;
    private static final int MAX_EVENT_IDS = 2000;
    private static final int MAX_PAYLOAD_CHARS = 512 * 1024;

    private final ConcurrentHashMap<String, BoardRoom> rooms = new ConcurrentHashMap<>();
    private final PermissionService permissionService;
    private final JsonMapper jsonMapper;

    public CollaborationService(PermissionService permissionService, JsonMapper jsonMapper) {
        this.permissionService = permissionService;
        this.jsonMapper = jsonMapper;
    }

    public record MemberSession(WebSocketSession session, Long userId, String username, String role) {
    }

    public record OpMessage(String eventId, Long userId, String username, String eventType,
                            Map<String, Object> payload, long timestamp, long version) {
    }

    public record JoinResult(List<Map<String, Object>> members, List<OpMessage> pendingOps, long version) {
    }

    static final class BoardRoom {
        final String boardId;
        final ConcurrentHashMap<String, MemberSession> sessions = new ConcurrentHashMap<>();

        BoardRoom(String boardId) {
            this.boardId = boardId;
        }

        final AtomicLong version = new AtomicLong(0);
        final List<OpMessage> pendingOps = new ArrayList<>();
        final Set<String> seenEventIds = new LinkedHashSet<>();
        final Object lock = new Object();
    }

    /**
     * 加入房间：权限校验在服务端强制进行。
     */
    public JoinResult join(String boardId, WebSocketSession session, Long userId, String username, String shareId) {
        permissionService.requireBoardExists(boardId);
        String role = permissionService.effectiveRole(boardId, userId, shareId);
        if (role == null) {
            throw BizException.notFound("白板不存在或无权访问");
        }
        if (userId == null) {
            role = PermissionService.VIEWER; // 匿名一律只读
        }

        BoardRoom room = rooms.computeIfAbsent(boardId, BoardRoom::new);
        String displayName = username != null ? username : "游客" + session.getId().substring(Math.max(0, session.getId().length() - 4));
        MemberSession ms = new MemberSession(session, userId, displayName, role);

        boolean firstForUser = room.sessions.values().stream()
                .noneMatch(s -> userId != null && userId.equals(s.userId));
        room.sessions.put(session.getId(), ms);

        List<Map<String, Object>> members = memberList(room);
        if (firstForUser) {
            // 加入通知不发给加入者本人（它自己会收到 joined + 成员列表）
            broadcast(room, session, presenceMessage("join", ms, members));
            log.info("用户加入白板房间: boardId={}, user={}, role={}, 当前{}人",
                    boardId, displayName, role, members.size());
        }

        List<OpMessage> ops;
        long version;
        synchronized (room.lock) {
            ops = List.copyOf(room.pendingOps);
            version = room.version.get();
        }
        return new JoinResult(members, ops, version);
    }

    /** 离开房间 */
    public void leave(String boardId, WebSocketSession session) {
        BoardRoom room = rooms.get(boardId);
        if (room == null) {
            return;
        }
        MemberSession ms = room.sessions.remove(session.getId());
        if (ms == null) {
            return;
        }
        boolean stillPresent = room.sessions.values().stream()
                .anyMatch(s -> ms.userId() != null && ms.userId().equals(s.userId()));
        List<Map<String, Object>> members = memberList(room);
        if (!stillPresent) {
            broadcast(room, null, presenceMessage("leave", ms, members));
        }
        log.info("用户离开白板房间: boardId={}, user={}, 剩余{}人", boardId, ms.username(), members.size());
        if (room.sessions.isEmpty()) {
            rooms.remove(boardId, room);
        }
    }

    /**
     * 广播操作事件：发送者不收到自己的广播（返回 ack）。
     */
    public void broadcastOp(String boardId, WebSocketSession session, String eventId,
                            String eventType, Map<String, Object> payload) {
        BoardRoom room = rooms.get(boardId);
        MemberSession ms = room == null ? null : room.sessions.get(session.getId());
        if (ms == null) {
            throw BizException.badRequest("尚未加入白板房间");
        }
        if (!PermissionService.canWrite(ms.role())) {
            throw BizException.forbidden("当前为只读权限，不能编辑白板");
        }
        if (!ALLOWED_EVENT_TYPES.contains(eventType)) {
            throw BizException.badRequest("不支持的事件类型：" + eventType);
        }
        if (eventId == null || eventId.isBlank() || eventId.length() > 64) {
            throw BizException.badRequest("eventId 非法");
        }
        String payloadJson;
        try {
            payloadJson = jsonMapper.writeValueAsString(payload == null ? Map.of() : payload);
        } catch (JacksonException e) {
            throw BizException.badRequest("事件内容序列化失败");
        }
        if (payloadJson.length() > MAX_PAYLOAD_CHARS) {
            throw BizException.badRequest("事件内容过大");
        }

        OpMessage op;
        synchronized (room.lock) {
            if (!room.seenEventIds.add(eventId)) {
                return; // 重复事件，静默忽略（幂等）
            }
            if (room.seenEventIds.size() > MAX_EVENT_IDS) {
                var it = room.seenEventIds.iterator();
                it.next();
                it.remove();
            }
            long version = room.version.incrementAndGet();
            op = new OpMessage(eventId, ms.userId(), ms.username(), eventType, payload, System.currentTimeMillis(), version);
            room.pendingOps.add(op);
            if (room.pendingOps.size() > MAX_PENDING_OPS) {
                room.pendingOps.remove(0);
            }
        }
        broadcast(room, session, Map.of(
                "type", "op",
                "eventId", op.eventId(),
                "userId", op.userId() == null ? "" : op.userId(),
                "username", op.username(),
                "eventType", op.eventType(),
                "payload", op.payload() == null ? Map.of() : op.payload(),
                "timestamp", op.timestamp(),
                "version", op.version()));
        send(session, Map.of("type", "op-ack", "eventId", eventId, "version", op.version()));
    }

    /** 光标位置广播（不进入历史） */
    public void broadcastCursor(String boardId, WebSocketSession session, Map<String, Object> position) {
        BoardRoom room = rooms.get(boardId);
        MemberSession ms = room == null ? null : room.sessions.get(session.getId());
        if (ms == null || ms.userId() == null) {
            return;
        }
        broadcast(room, session, Map.of(
                "type", "cursor",
                "userId", ms.userId(),
                "username", ms.username(),
                "x", position.getOrDefault("x", 0),
                "y", position.getOrDefault("y", 0)));
    }

    /** 保存白板后：清空待同步事件（全量状态已落库） */
    public void notifySaved(String boardId) {
        BoardRoom room = rooms.get(boardId);
        if (room == null) {
            return;
        }
        synchronized (room.lock) {
            room.pendingOps.clear();
        }
        broadcast(room, null, Map.of("type", "state", "boardId", boardId, "action", "saved"));
    }

    /**
     * 服务端副作用修改画布（如 AI 整理应用）后：清空待同步事件并通知客户端重新拉取全量状态。
     */
    public void notifyReload(String boardId) {
        BoardRoom room = rooms.get(boardId);
        if (room == null) {
            return;
        }
        synchronized (room.lock) {
            room.pendingOps.clear();
        }
        broadcast(room, null, Map.of("type", "state", "boardId", boardId, "action", "reload"));
    }

    /** 删除白板后：通知所有客户端并关闭连接 */
    public void notifyDeleted(String boardId) {
        BoardRoom room = rooms.remove(boardId);
        if (room == null) {
            return;
        }
        broadcast(room, null, Map.of("type", "state", "boardId", boardId, "action", "board-deleted"));
        for (MemberSession ms : room.sessions.values()) {
            closeQuietly(ms.session());
        }
    }

    /** 断开连接时的清理入口 */
    public void handleSessionClosed(WebSocketSession session) {
        for (String boardId : rooms.keySet()) {
            BoardRoom room = rooms.get(boardId);
            if (room != null && room.sessions.containsKey(session.getId())) {
                leave(boardId, session);
            }
        }
    }

    public void sendError(WebSocketSession session, int code, String message, String requestId) {
        Map<String, Object> msg = new LinkedHashMap<>();
        msg.put("type", "error");
        msg.put("code", code);
        msg.put("message", message);
        if (requestId != null) {
            msg.put("requestId", requestId);
        }
        send(session, msg);
    }

    public void sendJson(WebSocketSession session, Map<String, Object> msg) {
        send(session, msg);
    }

    // ---------- 内部工具 ----------

    private List<Map<String, Object>> memberList(BoardRoom room) {
        List<Map<String, Object>> members = new ArrayList<>();
        for (MemberSession ms : room.sessions.values()) {
            members.add(Map.of(
                    "userId", ms.userId() == null ? "" : ms.userId(),
                    "username", ms.username(),
                    "role", ms.role()));
        }
        return members;
    }

    private Map<String, Object> presenceMessage(String action, MemberSession ms, List<Map<String, Object>> members) {
        return Map.of(
                "type", "presence",
                "action", action,
                "member", Map.of(
                        "userId", ms.userId() == null ? "" : ms.userId(),
                        "username", ms.username(),
                        "role", ms.role()),
                "members", members);
    }

    private void broadcast(BoardRoom room, WebSocketSession exclude, Map<String, Object> msg) {
        String text;
        try {
            text = jsonMapper.writeValueAsString(msg);
        } catch (JacksonException e) {
            log.warn("WS 消息序列化失败: {}", e.getMessage());
            return;
        }
        for (MemberSession ms : room.sessions.values()) {
            if (exclude != null && ms.session().getId().equals(exclude.getId())) {
                continue;
            }
            sendText(ms.session(), text);
        }
    }

    private void send(WebSocketSession session, Map<String, Object> msg) {
        try {
            sendText(session, jsonMapper.writeValueAsString(msg));
        } catch (JacksonException e) {
            log.warn("WS 消息序列化失败: {}", e.getMessage());
        }
    }

    private void sendText(WebSocketSession session, String text) {
        if (!session.isOpen()) {
            return;
        }
        try {
            synchronized (session) {
                session.sendMessage(new TextMessage(text));
            }
        } catch (IOException | IllegalStateException e) {
            log.warn("WS 发送失败，断开连接: {}", e.getMessage());
            handleSessionClosed(session);
            closeQuietly(session);
        }
    }

    private void closeQuietly(WebSocketSession session) {
        try {
            if (session.isOpen()) {
                session.close();
            }
        } catch (IOException ignored) {
        }
    }
}
