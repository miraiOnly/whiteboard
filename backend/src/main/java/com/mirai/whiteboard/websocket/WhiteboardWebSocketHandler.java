package com.mirai.whiteboard.websocket;

import com.mirai.whiteboard.exception.BizException;
import com.mirai.whiteboard.service.CollaborationService;
import com.mirai.whiteboard.service.CollaborationService.JoinResult;
import com.mirai.whiteboard.service.CollaborationService.OpMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 协作 WebSocket 处理器。
 *
 * 客户端 -> 服务端：
 *   {"type":"join","boardId":"...","shareId":"...","requestId":"..."}
 *   {"type":"op","boardId":"...","eventId":"...","eventType":"object:modified","payload":{...}}
 *   {"type":"cursor","boardId":"...","x":1,"y":2}
 *   {"type":"leave","boardId":"..."}
 *   {"type":"ping"}
 *
 * 服务端 -> 客户端：
 *   {"type":"hello","protocol":1}
 *   {"type":"joined","boardId":"...","members":[...],"version":n,"requestId":"..."}
 *   {"type":"ops","ops":[...],"version":n}
 *   {"type":"op", ...} / {"type":"op-ack","eventId":"...","version":n}
 *   {"type":"presence","action":"join|leave","member":{...},"members":[...]}
 *   {"type":"cursor","userId":...,"username":"...","x":..,"y":..}
 *   {"type":"state","boardId":"...","action":"saved|reload|board-deleted"}
 *   {"type":"error","code":403,"message":"...","requestId":"..."}
 *   {"type":"pong"}
 */
@Component
public class WhiteboardWebSocketHandler extends TextWebSocketHandler {

    private static final Logger log = LoggerFactory.getLogger(WhiteboardWebSocketHandler.class);

    private final CollaborationService collaborationService;
    private final JsonMapper jsonMapper;
    /** sessionId -> 已加入的 boardId 集合 */
    private final ConcurrentHashMap<String, java.util.Set<String>> sessionBoards = new ConcurrentHashMap<>();

    public WhiteboardWebSocketHandler(CollaborationService collaborationService, JsonMapper jsonMapper) {
        this.collaborationService = collaborationService;
        this.jsonMapper = jsonMapper;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        sessionBoards.put(session.getId(), ConcurrentHashMap.newKeySet());
        collaborationService.sendJson(session, Map.of("type", "hello", "protocol", 1));
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        Map<String, Object> msg;
        try {
            msg = jsonMapper.readValue(message.getPayload(), new TypeReference<Map<String, Object>>() {
            });
        } catch (JacksonException e) {
            collaborationService.sendError(session, 400, "消息不是合法 JSON", null);
            return;
        }
        if (msg == null) {
            collaborationService.sendError(session, 400, "消息为空", null);
            return;
        }
        String type = str(msg.get("type"));
        String requestId = str(msg.get("requestId"));
        try {
            switch (type == null ? "" : type) {
                case "join" -> handleJoin(session, msg, requestId);
                case "leave" -> handleLeave(session, msg);
                case "op" -> handleOp(session, msg, requestId);
                case "cursor" -> handleCursor(session, msg);
                case "ping" -> collaborationService.sendJson(session, Map.of("type", "pong"));
                default -> collaborationService.sendError(session, 400, "未知消息类型", requestId);
            }
        } catch (BizException e) {
            collaborationService.sendError(session, e.getCode(), e.getMessage(), requestId);
        } catch (Exception e) {
            log.error("WebSocket 消息处理异常: {}", e.getMessage(), e);
            collaborationService.sendError(session, 500, "服务器内部错误", requestId);
        }
    }

    private void handleJoin(WebSocketSession session, Map<String, Object> msg, String requestId) {
        String boardId = str(msg.get("boardId"));
        if (boardId == null || boardId.isBlank()) {
            throw BizException.badRequest("缺少 boardId");
        }
        String shareId = str(msg.get("shareId"));
        Long userId = (Long) session.getAttributes().get("userId");
        String username = (String) session.getAttributes().get("username");

        JoinResult result = collaborationService.join(boardId, session, userId, username, shareId);
        sessionBoards.computeIfAbsent(session.getId(), k -> ConcurrentHashMap.newKeySet()).add(boardId);

        Map<String, Object> joined = new LinkedHashMap<>();
        joined.put("type", "joined");
        joined.put("boardId", boardId);
        joined.put("members", result.members());
        joined.put("version", result.version());
        if (requestId != null) {
            joined.put("requestId", requestId);
        }
        collaborationService.sendJson(session, joined);

        if (!result.pendingOps().isEmpty()) {
            List<Map<String, Object>> ops = new ArrayList<>();
            for (OpMessage op : result.pendingOps()) {
                ops.add(opToMap(op));
            }
            Map<String, Object> replay = new LinkedHashMap<>();
            replay.put("type", "ops");
            replay.put("ops", ops);
            replay.put("version", result.version());
            collaborationService.sendJson(session, replay);
        }
    }

    private void handleLeave(WebSocketSession session, Map<String, Object> msg) {
        String boardId = str(msg.get("boardId"));
        if (boardId != null && !boardId.isBlank()) {
            collaborationService.leave(boardId, session);
            var boards = sessionBoards.get(session.getId());
            if (boards != null) {
                boards.remove(boardId);
            }
        }
    }

    private void handleOp(WebSocketSession session, Map<String, Object> msg, String requestId) {
        String boardId = str(msg.get("boardId"));
        String eventId = str(msg.get("eventId"));
        String eventType = str(msg.get("eventType"));
        if (boardId == null || boardId.isBlank()) {
            throw BizException.badRequest("缺少 boardId");
        }
        if (eventId == null || eventId.isBlank()) {
            throw BizException.badRequest("缺少 eventId");
        }
        Object payloadObj = msg.get("payload");
        Map<String, Object> payload = Map.of();
        if (payloadObj instanceof Map<?, ?> m) {
            @SuppressWarnings("unchecked")
            Map<String, Object> cast = (Map<String, Object>) m;
            payload = cast;
        }
        collaborationService.broadcastOp(boardId, session, eventId, eventType, payload);
    }

    private void handleCursor(WebSocketSession session, Map<String, Object> msg) {
        String boardId = str(msg.get("boardId"));
        if (boardId == null || boardId.isBlank()) {
            return;
        }
        Map<String, Object> position = new LinkedHashMap<>();
        position.put("x", msg.getOrDefault("x", 0));
        position.put("y", msg.getOrDefault("y", 0));
        collaborationService.broadcastCursor(boardId, session, position);
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        sessionBoards.remove(session.getId());
        collaborationService.handleSessionClosed(session);
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        log.debug("WebSocket 传输异常: {}", exception.getMessage());
        sessionBoards.remove(session.getId());
        collaborationService.handleSessionClosed(session);
    }

    private static Map<String, Object> opToMap(OpMessage op) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("eventId", op.eventId());
        m.put("userId", op.userId() == null ? "" : op.userId());
        m.put("username", op.username());
        m.put("eventType", op.eventType());
        m.put("payload", op.payload() == null ? Map.of() : op.payload());
        m.put("timestamp", op.timestamp());
        m.put("version", op.version());
        return m;
    }

    private static String str(Object o) {
        return o instanceof String s ? s : null;
    }
}
