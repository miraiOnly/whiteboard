package com.mirai.whiteboard.ai;

import com.mirai.whiteboard.ai.CanvasContextExtractor.CanvasContext;
import com.mirai.whiteboard.dto.AiDtos.AiApplyRequest;
import com.mirai.whiteboard.dto.AiDtos.AiBoardRequest;
import com.mirai.whiteboard.dto.AiDtos.AiChatRequest;
import com.mirai.whiteboard.dto.AiDtos.AiGenerateRequest;
import com.mirai.whiteboard.dto.AiDtos.AiTopicRequest;
import com.mirai.whiteboard.entity.Whiteboard;
import com.mirai.whiteboard.exception.BizException;
import com.mirai.whiteboard.mapper.WhiteboardMapper;
import com.mirai.whiteboard.service.CollaborationService;
import com.mirai.whiteboard.service.PermissionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.HashSet;
import java.util.Set;

/**
 * AI 白板能力：总结、问答、思维导图、内容生成、智能整理（预览 + 应用）。
 * 所有模型输出都会经过结构校验，不信任模型返回的对象 id / 坐标。
 */
@Service
public class AiService {

    private static final Logger log = LoggerFactory.getLogger(AiService.class);

    private static final int MAX_MINDMAP_NODES = 60;
    private static final int MAX_GENERATED_OBJECTS = 40;
    private static final int MAX_ORGANIZE_OBJECTS = 80;
    private static final int MAX_HISTORY = 8;

    private final AiClient aiClient;
    private final CanvasContextExtractor extractor;
    private final AiRateLimiter rateLimiter;
    private final WhiteboardMapper whiteboardMapper;
    private final PermissionService permissionService;
    private final CollaborationService collaborationService;
    private final JsonMapper jsonMapper;

    public AiService(AiClient aiClient, CanvasContextExtractor extractor, AiRateLimiter rateLimiter,
                     WhiteboardMapper whiteboardMapper, PermissionService permissionService,
                     CollaborationService collaborationService, JsonMapper jsonMapper) {
        this.aiClient = aiClient;
        this.extractor = extractor;
        this.rateLimiter = rateLimiter;
        this.whiteboardMapper = whiteboardMapper;
        this.permissionService = permissionService;
        this.collaborationService = collaborationService;
        this.jsonMapper = jsonMapper;
    }

    public Map<String, Object> status() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("configured", aiClient.configured());
        result.put("model", aiClient.model());
        result.put("baseUrl", aiClient.baseUrl());
        return result;
    }

    // ---------------- 6.1 白板总结 ----------------

    public Map<String, Object> summarize(AiBoardRequest req, Long userId) {
        rateLimiter.check(userId);
        Whiteboard board = loadBoard(req.boardId(), userId, req.shareId());
        CanvasContext ctx = extractor.extract(board.getContent());

        String system = """
                你是白板内容分析助手。根据用户提供的白板对象清单，总结白板内容。
                只输出 JSON，不要 markdown 代码块、不要额外解释。JSON 格式：
                {"title":"白板主题","keyPoints":["核心观点1","核心观点2"],"conclusion":"一句话结论","todos":["待办1"]}
                要求：keyPoints 3-8 条；todos 可以为空数组；全部使用中文。""";
        String user = "白板标题：" + board.getTitle() + "\n\n画布对象清单：\n"
                + (ctx.text().isBlank() ? "（白板为空）" : ctx.text());

        String content = aiClient.chat(messages(system, user), true);
        Map<String, Object> raw = parseJsonObject(content);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("title", strOr(raw.get("title"), board.getTitle()));
        result.put("keyPoints", stringList(raw.get("keyPoints")));
        result.put("conclusion", strOr(raw.get("conclusion"), ""));
        result.put("todos", stringList(raw.get("todos")));
        result.put("objectCount", ctx.objectCount());
        result.put("typeCounts", ctx.typeCounts());
        log.info("AI 总结完成: boardId={}, 对象数={}", req.boardId(), ctx.objectCount());
        return result;
    }

    // ---------------- 6.5 白板问答 ----------------

    public Map<String, Object> chat(AiChatRequest req, Long userId) {
        rateLimiter.check(userId);
        Whiteboard board = loadBoard(req.boardId(), userId, req.shareId());
        CanvasContext ctx = extractor.extract(board.getContent());

        String system = """
                你是白板 AI 助手，必须结合白板内容回答用户问题。
                规则：
                1. 回答基于下面提供的白板对象清单，不要编造白板上没有的内容；如果白板信息不足，明确说明。
                2. 使用简洁的中文，必要时用分点列举。
                3. 用户要求整理成思维导图/流程图时，给出层级或步骤的文字结构，前端会负责绘制。

                白板标题：""" + board.getTitle() + "\n\n白板对象清单：\n"
                + (ctx.text().isBlank() ? "（白板为空）" : ctx.text());

        List<Map<String, String>> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", system));
        if (req.history() != null) {
            List<Map<String, String>> history = req.history();
            int from = Math.max(0, history.size() - MAX_HISTORY);
            for (int i = from; i < history.size(); i++) {
                Map<String, String> h = history.get(i);
                String role = h.get("role");
                String content = h.get("content");
                if (content == null || content.isBlank()) {
                    continue;
                }
                if (!"user".equals(role) && !"assistant".equals(role)) {
                    continue;
                }
                messages.add(Map.of("role", role,
                        "content", content.length() > 2000 ? content.substring(0, 2000) : content));
            }
        }
        messages.add(Map.of("role", "user", "content", req.message()));

        String reply = aiClient.chat(messages, false);
        return Map.of("reply", reply.trim());
    }

    // ---------------- 6.3 思维导图 ----------------

    public Map<String, Object> mindmap(AiTopicRequest req, Long userId) {
        rateLimiter.check(userId);
        // 校验访问权限（读取白板即视为查看权限即可）
        loadBoard(req.boardId(), userId, req.shareId());

        String system = """
                你是思维导图生成助手。根据用户给出的主题，生成结构化的思维导图。
                只输出 JSON，不要 markdown 代码块。JSON 格式：
                {"nodes":[{"id":"n1","text":"中心主题","parentId":null},{"id":"n2","text":"分支1","parentId":"n1"}]}
                要求：
                1. 有且只有一个 parentId 为 null 的中心节点；
                2. 每个节点 id 唯一（n1、n2…），parentId 必须指向已存在的节点且不能成环；
                3. 层级 2-3 层，节点总数 8-25 个，中文优先，文本简短（不超过 20 字）。""";
        String user = "主题：" + req.topic();

        String content = aiClient.chat(messages(system, user), true);
        Map<String, Object> raw = parseJsonObject(content);
        List<Map<String, Object>> nodes = validateMindmap(raw.get("nodes"));
        return Map.of("nodes", nodes, "topic", req.topic());
    }

    // ---------------- 6.4 内容生成 ----------------

    public Map<String, Object> generate(AiGenerateRequest req, Long userId) {
        rateLimiter.check(userId);
        loadBoard(req.boardId(), userId, req.shareId());

        String kindDesc = switch (req.kind()) {
            case "sticky" -> "头脑风暴便签：每个观点一张便签（kind=sticky），文本简短，颜色柔和";
            case "flow" -> "流程图：步骤用 kind=shape（矩形）表示，步骤间用 kind=line 连接（fromIndex/toIndex 指向 shapes 数组下标）";
            case "plan" -> "学习/行动计划：按步骤生成便签或文本框（kind=sticky/text）";
            default -> "知识点结构：中心主题 + 分支，使用 kind=sticky/shape/text";
        };

        String system = """
                你是白板内容生成助手。根据用户要求生成可编辑的白板对象。
                只输出 JSON，不要 markdown 代码块。JSON 格式：
                {"title":"内容标题","objects":[
                  {"kind":"sticky","text":"便签内容","x":80,"y":80,"width":180,"height":100,"color":"#f1c40f"},
                  {"kind":"shape","text":"步骤一","x":80,"y":220,"width":160,"height":70},
                  {"kind":"line","fromIndex":0,"toIndex":1},
                  {"kind":"text","text":"说明文字","x":80,"y":20}
                ]}
                要求：
                1. 本次类型：""" + kindDesc + """
                2. 坐标画布范围 0-1600（x）、0-900（y），对象不重叠、排布整齐；
                3. 对象总数不超过 30；line 的 fromIndex/toIndex 必须指向同一批对象中 shape 的下标；
                4. 文本使用中文。""";
        String user = "用户要求：" + req.prompt();

        String content = aiClient.chat(messages(system, user), true);
        Map<String, Object> raw = parseJsonObject(content);
        List<Map<String, Object>> objects = validateGenerated(raw.get("objects"));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("title", strOr(raw.get("title"), "AI 生成内容"));
        result.put("objects", objects);
        return result;
    }

    // ---------------- 6.2 智能整理（预览） ----------------

    public Map<String, Object> organize(AiBoardRequest req, Long userId) {
        rateLimiter.check(userId);
        Whiteboard board = loadBoard(req.boardId(), userId, req.shareId());
        List<Map<String, Object>> objects = extractor.compactObjects(board.getContent(), MAX_ORGANIZE_OBJECTS);
        if (objects.isEmpty()) {
            throw BizException.badRequest("白板为空，没有可整理的内容");
        }
        String objectsJson = toJson(objects);

        String system = """
                你是白板整理助手。请将混乱的白板内容按主题分组，并给出每组新的位置（目标区域左上角坐标）。
                只输出 JSON，不要 markdown 代码块。JSON 格式：
                {"groups":[{"name":"分组名","objectIds":["id1","id2"],"targetLeft":80,"targetTop":80}],"note":"整理说明"}
                要求：
                1. objectIds 只能使用用户提供的对象 id；
                2. 每个对象最多出现在一个分组中；无法归类的可以不放进任何组；
                3. targetLeft 范围 40-1400，targetTop 范围 40-800，组与组之间留出空间；
                4. 组名简短（中文不超过 10 字），note 用一句话说明整理思路。""";
        String user = "当前白板对象（id/type/text/left/top）：\n" + objectsJson;

        String content = aiClient.chat(messages(system, user), true);
        Map<String, Object> raw = parseJsonObject(content);
        Map<String, Object> plan = validateOrganizePlan(raw, board.getContent(), true);
        plan.put("boardId", req.boardId());
        return plan;
    }

    // ---------------- 智能整理（应用） ----------------

    public Map<String, Object> applyOrganize(AiApplyRequest req, Long userId) {
        permissionService.requireEditor(req.boardId(), userId, req.shareId());
        Whiteboard board = whiteboardMapper.findById(req.boardId());
        if (board == null) {
            throw BizException.notFound("白板不存在");
        }
        if (req.plan() == null) {
            throw BizException.badRequest("缺少整理方案");
        }
        Map<String, Object> content = deepCopy(board.getContent());
        Map<String, Object> plan = validateOrganizePlan(req.plan(), content, false);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> groups = (List<Map<String, Object>>) plan.get("groups");

        int moved = 0;
        for (Map<String, Object> group : groups) {
            @SuppressWarnings("unchecked")
            List<String> ids = (List<String>) group.get("objectIds");
            List<Map<String, Object>> groupObjects = new ArrayList<>();
            for (String id : ids) {
                Map<String, Object> obj = CanvasContextExtractor.findById(content, id);
                if (obj != null) {
                    groupObjects.add(obj);
                }
            }
            if (groupObjects.isEmpty()) {
                continue;
            }
            // 目标语义：该组围盒的左上角对齐到 targetLeft/targetTop（与提示词“目标区域左上角坐标”一致），
            // 组内对象保持相对布局整体平移。
            double minLeft = Double.POSITIVE_INFINITY;
            double minTop = Double.POSITIVE_INFINITY;
            for (Map<String, Object> obj : groupObjects) {
                double[] box = objectTopLeft(obj);
                minLeft = Math.min(minLeft, box[0]);
                minTop = Math.min(minTop, box[1]);
            }
            if (!Double.isFinite(minLeft) || !Double.isFinite(minTop)) {
                continue;
            }
            double deltaLeft = CanvasContextExtractor.num(group.get("targetLeft")) - minLeft;
            double deltaTop = CanvasContextExtractor.num(group.get("targetTop")) - minTop;
            for (Map<String, Object> obj : groupObjects) {
                obj.put("left", round1(CanvasContextExtractor.num(obj.get("left")) + deltaLeft));
                obj.put("top", round1(CanvasContextExtractor.num(obj.get("top")) + deltaTop));
                moved++;
            }
        }
        if (moved == 0) {
            throw BizException.badRequest("整理方案中没有可移动的对象");
        }
        whiteboardMapper.updateContent(req.boardId(), content);
        collaborationService.notifyReload(req.boardId());
        log.info("AI 整理已应用: boardId={}, user={}, moved={}", req.boardId(), userId, moved);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("moved", moved);
        result.put("groups", groups.size());
        result.put("note", plan.get("note"));
        return result;
    }

    // ---------------- 校验 ----------------

    private Map<String, Object> validateOrganizePlan(Map<String, Object> raw, Map<String, Object> content,
                                                     boolean fromModel) {
        Object groupsObj = raw.get("groups");
        if (!(groupsObj instanceof List<?> groupList)) {
            throw fromModel
                    ? BizException.aiError("AI 返回的整理方案格式不正确，请重试")
                    : BizException.badRequest("整理方案的格式不正确");
        }
        List<Map<String, Object>> groups = new ArrayList<>();
        Set<String> usedIds = new HashSet<>();
        for (Object g : groupList) {
            if (!(g instanceof Map<?, ?> gm)) {
                continue;
            }
            Object idsObj = gm.get("objectIds");
            if (!(idsObj instanceof List<?> ids)) {
                continue;
            }
            List<String> validIds = new ArrayList<>();
            for (Object idObj : ids) {
                String id = String.valueOf(idObj);
                if (usedIds.contains(id)) {
                    continue;
                }
                if (CanvasContextExtractor.findById(content, id) != null) {
                    validIds.add(id);
                    usedIds.add(id);
                }
            }
            if (validIds.isEmpty()) {
                continue;
            }
            Map<String, Object> group = new LinkedHashMap<>();
            group.put("name", strOr(gm.get("name"), "未命名分组"));
            group.put("objectIds", validIds);
            group.put("targetLeft", clamp(CanvasContextExtractor.num(gm.get("targetLeft")), 40, 1400));
            group.put("targetTop", clamp(CanvasContextExtractor.num(gm.get("targetTop")), 40, 800));
            groups.add(group);
            if (groups.size() >= 12) {
                break;
            }
        }
        if (groups.isEmpty()) {
            throw fromModel
                    ? BizException.aiError("AI 未能给出有效的整理方案，请重试")
                    : BizException.badRequest("整理方案中没有当前白板的有效对象");
        }
        Map<String, Object> plan = new LinkedHashMap<>();
        plan.put("groups", groups);
        plan.put("note", strOr(raw.get("note"), ""));
        return plan;
    }

    private List<Map<String, Object>> validateMindmap(Object nodesObj) {
        if (!(nodesObj instanceof List<?> list)) {
            throw BizException.aiError("AI 返回的思维导图格式不正确，请重试");
        }
        List<Map<String, Object>> raw = new ArrayList<>();
        for (Object n : list) {
            if (n instanceof Map<?, ?> m) {
                Map<String, Object> node = new LinkedHashMap<>();
                node.put("id", String.valueOf(m.get("id") == null ? "" : m.get("id")));
                node.put("text", strOr(m.get("text"), "未命名节点"));
                node.put("parentId", m.get("parentId") == null ? null : String.valueOf(m.get("parentId")));
                raw.add(node);
            }
            if (raw.size() >= MAX_MINDMAP_NODES) {
                break;
            }
        }
        if (raw.isEmpty()) {
            throw BizException.aiError("AI 返回的思维导图为空，请重试");
        }
        // 修复 id 缺失/重复，并确保只有一个根节点
        List<Map<String, Object>> nodes = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        Map<String, Object> root = null;
        int seq = 1;
        for (Map<String, Object> node : raw) {
            String id = String.valueOf(node.get("id"));
            if (id.isBlank() || ids.contains(id)) {
                id = "n" + seq;
            }
            while (ids.contains(id)) {
                id = "n" + (++seq);
            }
            node.put("id", id);
            ids.add(id);
            nodes.add(node);
            if (node.get("parentId") == null && root == null) {
                root = node;
            }
        }
        if (root == null) {
            root = nodes.get(0);
            root.put("parentId", null);
        }
        // parentId 必须存在且不能指向自己/成环；不合法则挂到根节点
        for (Map<String, Object> node : nodes) {
            String parentId = (String) node.get("parentId");
            if (parentId == null) {
                continue;
            }
            if (parentId.equals(node.get("id")) || !ids.contains(parentId) || createsCycle(node, nodes)) {
                node.put("parentId", root.get("id"));
            }
        }
        return nodes;
    }

    private boolean createsCycle(Map<String, Object> node, List<Map<String, Object>> nodes) {
        Map<String, String> parentOf = new LinkedHashMap<>();
        for (Map<String, Object> n : nodes) {
            parentOf.put((String) n.get("id"), (String) n.get("parentId"));
        }
        Set<String> visited = new HashSet<>();
        String current = (String) node.get("id");
        while (current != null) {
            if (!visited.add(current)) {
                return true;
            }
            current = parentOf.get(current);
        }
        return false;
    }

    private List<Map<String, Object>> validateGenerated(Object objectsObj) {
        if (!(objectsObj instanceof List<?> list)) {
            throw BizException.aiError("AI 返回的内容格式不正确，请重试");
        }
        List<Map<String, Object>> objects = new ArrayList<>();
        int shapeCount = 0;
        for (Object o : list) {
            if (objects.size() >= MAX_GENERATED_OBJECTS) {
                break;
            }
            if (!(o instanceof Map<?, ?> m)) {
                continue;
            }
            String kind = strOr(m.get("kind"), "text");
            if (!Set.of("sticky", "shape", "text", "line").contains(kind)) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("kind", kind);
            if ("line".equals(kind)) {
                item.put("fromIndex", clampInt(CanvasContextExtractor.num(m.get("fromIndex")), 0, 100));
                item.put("toIndex", clampInt(CanvasContextExtractor.num(m.get("toIndex")), 0, 100));
                objects.add(item);
                continue;
            }
            String text = strOr(m.get("text"), "");
            if (text.isBlank()) {
                continue;
            }
            if (text.length() > 120) {
                text = text.substring(0, 120);
            }
            item.put("text", text);
            item.put("x", clamp(CanvasContextExtractor.num(m.get("x")), 0, 1600));
            item.put("y", clamp(CanvasContextExtractor.num(m.get("y")), 0, 900));
            if ("sticky".equals(kind)) {
                item.put("width", clamp(CanvasContextExtractor.num(m.get("width")), 100, 300));
                item.put("height", clamp(CanvasContextExtractor.num(m.get("height")), 60, 200));
                item.put("color", safeColor(m.get("color")));
            } else if ("shape".equals(kind)) {
                item.put("width", clamp(CanvasContextExtractor.num(m.get("width")), 80, 300));
                item.put("height", clamp(CanvasContextExtractor.num(m.get("height")), 40, 200));
                shapeCount++;
                item.put("shapeIndex", shapeCount - 1);
            }
            objects.add(item);
        }
        if (objects.isEmpty()) {
            throw BizException.aiError("AI 未生成有效内容，请重试");
        }
        return objects;
    }

    // ---------------- 工具 ----------------

    private Whiteboard loadBoard(String boardId, Long userId, String shareId) {
        permissionService.requireViewer(boardId, userId, shareId);
        Whiteboard board = whiteboardMapper.findById(boardId);
        if (board == null) {
            throw BizException.notFound("白板不存在");
        }
        return board;
    }

    private Map<String, Object> deepCopy(Map<String, Object> value) {
        if (value == null) {
            return new LinkedHashMap<>();
        }
        if (value.isEmpty()) {
            return new LinkedHashMap<>();
        }
        try {
            return jsonMapper.readValue(jsonMapper.writeValueAsString(value),
                    new TypeReference<Map<String, Object>>() {
                    });
        } catch (JacksonException e) {
            throw BizException.badRequest("画布内容损坏，无法处理");
        }
    }

    private Map<String, Object> parseJsonObject(String content) {
        String cleaned = content == null ? "" : content.trim();
        if (cleaned.startsWith("```")) {
            int start = cleaned.indexOf('\n');
            int end = cleaned.lastIndexOf("```");
            if (start >= 0 && end > start) {
                cleaned = cleaned.substring(start + 1, end).trim();
            }
        }
        try {
            Map<String, Object> parsed = jsonMapper.readValue(cleaned,
                    new TypeReference<Map<String, Object>>() {
                    });
            if (parsed == null) {
                throw BizException.aiError("AI 返回结果解析失败，请重试");
            }
            return parsed;
        } catch (JacksonException e) {
            log.warn("AI JSON 解析失败: {}", content == null ? "null" : content.substring(0, Math.min(200, content.length())));
            throw BizException.aiError("AI 返回结果不是有效 JSON，请重试");
        }
    }

    private String toJson(Object value) {
        try {
            return jsonMapper.writeValueAsString(value);
        } catch (JacksonException e) {
            throw BizException.badRequest("序列化失败");
        }
    }

    private static List<Map<String, String>> messages(String system, String user) {
        List<Map<String, String>> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", system));
        messages.add(Map.of("role", "user", "content", user));
        return messages;
    }

    private static List<String> stringList(Object value) {
        List<String> result = new ArrayList<>();
        if (value instanceof List<?> list) {
            for (Object o : list) {
                if (o != null && !String.valueOf(o).isBlank()) {
                    result.add(String.valueOf(o));
                }
            }
        }
        return result;
    }

    private static String strOr(Object value, String fallback) {
        if (value == null) {
            return fallback;
        }
        String s = String.valueOf(value).trim();
        return s.isBlank() ? fallback : s;
    }

    private static String safeColor(Object value) {
        String color = strOr(value, "#f1c40f");
        return color.matches("^#[0-9a-fA-F]{6}$") ? color : "#f1c40f";
    }

    private static double clamp(double value, double min, double max) {
        if (Double.isNaN(value) || Double.isInfinite(value)) {
            return min;
        }
        return Math.max(min, Math.min(max, value));
    }

    private static int clampInt(double value, int min, int max) {
        return (int) clamp(value, min, max);
    }

    private static double round1(double v) {
        return Math.round(v * 10) / 10.0;
    }

    /**
     * 估算对象包围盒左上角（忽略旋转，按 origin、scale 处理；缺省值按 Fabric 默认）。
     */
    private static double[] objectTopLeft(Map<String, Object> obj) {
        double left = CanvasContextExtractor.num(obj.get("left"));
        double top = CanvasContextExtractor.num(obj.get("top"));
        double width = CanvasContextExtractor.num(obj.get("width")) * scaleOf(obj.get("scaleX"));
        double height = CanvasContextExtractor.num(obj.get("height")) * scaleOf(obj.get("scaleY"));
        String originX = CanvasContextExtractor.str(obj.get("originX"));
        String originY = CanvasContextExtractor.str(obj.get("originY"));
        double cornerLeft = "center".equals(originX) ? left - width / 2
                : "right".equals(originX) ? left - width : left;
        double cornerTop = "center".equals(originY) ? top - height / 2
                : "bottom".equals(originY) ? top - height : top;
        return new double[]{cornerLeft, cornerTop};
    }

    private static double scaleOf(Object value) {
        if (value instanceof Number n && n.doubleValue() > 0) {
            return n.doubleValue();
        }
        return 1.0;
    }
}
