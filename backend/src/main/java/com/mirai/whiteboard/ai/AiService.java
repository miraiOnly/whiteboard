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
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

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
    private static final int MAX_ORGANIZE_RELATIONS = 20;
    private static final int MAX_HISTORY = 8;
    /** 整理布局参数（像素） */
    private static final double GROUP_PAD = 18;
    private static final double GROUP_GAP = 26;
    private static final double GROUP_TITLE_H = 34;
    private static final double MAX_GROUP_WIDTH = 600;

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
                你是白板整理助手。请将混乱的白板内容按主题分组、给出每组新的位置，并识别对象之间的逻辑关系。
                只输出 JSON，不要 markdown 代码块。JSON 格式：
                {"groups":[{"name":"分组名","objectIds":["id1","id2"],"targetLeft":80,"targetTop":80}],
                 "relations":[{"fromId":"id1","toId":"id2","label":"依赖"}],
                 "note":"整理说明"}
                要求：
                1. objectIds 与 relations 只能使用用户提供的对象 id；fromId 与 toId 不能相同；
                2. 每个对象最多出现在一个分组中；无法归类的可以不放进任何组；
                3. targetLeft 范围 40-1400，targetTop 范围 40-800；后端会把每组按网格重新排布，组与组之间请留出足够空间避免重叠；
                4. relations 表示对象之间的逻辑关系（顺序/依赖/因果/包含等），最多 20 条；label 用不超过 6 个字说明关系类型；没有明确关系时返回空数组；
                5. 组名简短（中文不超过 10 字），note 用一句话说明整理思路。""";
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
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> relations = (List<Map<String, Object>>) plan.get("relations");

        List<Object> objects = objectsList(content);
        // 移除上一次 AI 整理生成的标注（分组框/标题/关系线），避免重复叠加
        objects.removeIf(o -> o instanceof Map<?, ?> m && CanvasContextExtractor.isAnnotation(m));

        List<Object> frames = new ArrayList<>();
        List<Object> labels = new ArrayList<>();
        // 未被分组的对象保持原位，也加入障碍，避免分组框盖住它们
        Set<String> groupedIds = new HashSet<>();
        for (Map<String, Object> group : groups) {
            Object idsObj = group.get("objectIds");
            if (idsObj instanceof List<?> idList) {
                for (Object id : idList) {
                    groupedIds.add(String.valueOf(id));
                }
            }
        }
        List<double[]> placedBoxes = new ArrayList<>();
        for (Object o : objects) {
            if (!(o instanceof Map<?, ?> raw)) {
                continue;
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> obj = (Map<String, Object>) raw;
            if (CanvasContextExtractor.isAnnotation(obj)) {
                continue;
            }
            String id = CanvasContextExtractor.str(obj.get("id"));
            if (id != null && groupedIds.contains(id)) {
                continue;
            }
            double[] corner = objectTopLeft(obj);
            double[] size = objectSize(obj);
            placedBoxes.add(new double[]{corner[0], corner[1], size[0], size[1]});
        }
        List<double[]> labelObstacles = new ArrayList<>();
        Set<String> usedLabels = new HashSet<>();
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
            // 保持阅读顺序：从上到下、从左到右
            groupObjects.sort(Comparator
                    .comparingDouble((Map<String, Object> o) -> CanvasContextExtractor.num(o.get("top")))
                    .thenComparingDouble(o -> CanvasContextExtractor.num(o.get("left"))));
            String rawName = String.valueOf(group.get("name")).trim();
            String groupName = rawName.isBlank() ? "未命名分组" : rawName;
            // 组名与组内对象文字相同时（如对象“操作系统” + 分组“操作系统”），不再重复生成标题
            boolean titleDuplicated = groupObjects.stream()
                    .map(o -> CanvasContextExtractor.str(o.get("text")))
                    .anyMatch(t -> t != null && t.trim().equalsIgnoreCase(groupName));
            int n = groupObjects.size();
            double[][] sizes = new double[n][];
            double maxW = 0;
            for (int i = 0; i < n; i++) {
                sizes[i] = objectSize(groupObjects.get(i));
                maxW = Math.max(maxW, sizes[i][0]);
            }
            // 列数：按单对象最大宽度自适应（每组尽量不超过 MAX_GROUP_WIDTH），最多 3 列
            int colsByWidth = Math.max(1, (int) Math.floor(
                    (MAX_GROUP_WIDTH - GROUP_PAD * 2 + GROUP_GAP) / (maxW + GROUP_GAP)));
            int cols = Math.max(1, Math.min(3, Math.min(n, colsByWidth)));
            int rows = (int) Math.ceil((double) n / cols);
            double[] colWidths = new double[cols];
            double[] rowHeights = new double[rows];
            for (int i = 0; i < n; i++) {
                int col = i % cols;
                int row = i / cols;
                colWidths[col] = Math.max(colWidths[col], sizes[i][0]);
                rowHeights[row] = Math.max(rowHeights[row], sizes[i][1]);
            }
            double boxW = GROUP_PAD * 2 + (cols - 1) * GROUP_GAP;
            for (double w : colWidths) {
                boxW += w;
            }
            // 分组框宽度至少容纳标题文字（避免标题溢出框外）
            if (!titleDuplicated) {
                boxW = Math.max(boxW, estimateTextWidth(groupName, 18) + GROUP_PAD * 2);
            }
            double boxH = GROUP_TITLE_H + GROUP_PAD * 2 + (rows - 1) * GROUP_GAP;
            for (double h : rowHeights) {
                boxH += h;
            }
            double wantedLeft = clamp(CanvasContextExtractor.num(group.get("targetLeft")), 20, 1400);
            double wantedTop = clamp(CanvasContextExtractor.num(group.get("targetTop")), 20, 800);
            double[] pos = resolveBoxPosition(placedBoxes, wantedLeft, wantedTop, boxW, boxH);
            double boxLeft = pos[0];
            double boxTop = pos[1];
            placedBoxes.add(new double[]{boxLeft, boxTop, boxW, boxH});
            for (int i = 0; i < n; i++) {
                Map<String, Object> obj = groupObjects.get(i);
                int col = i % cols;
                int row = i / cols;
                double[] size = sizes[i];
                // 组内按网格重新排布（按列宽/行高布局，对象在单元格内居中），不再是整体平移
                double cellLeft = boxLeft + GROUP_PAD;
                for (int c = 0; c < col; c++) {
                    cellLeft += colWidths[c] + GROUP_GAP;
                }
                cellLeft += (colWidths[col] - size[0]) / 2;
                double cellTop = boxTop + GROUP_TITLE_H + GROUP_PAD;
                for (int r = 0; r < row; r++) {
                    cellTop += rowHeights[r] + GROUP_GAP;
                }
                cellTop += (rowHeights[row] - size[1]) / 2;
                double[] corner = objectTopLeft(obj);
                double deltaLeft = cellLeft - corner[0];
                double deltaTop = cellTop - corner[1];
                obj.put("left", round1(CanvasContextExtractor.num(obj.get("left")) + deltaLeft));
                obj.put("top", round1(CanvasContextExtractor.num(obj.get("top")) + deltaTop));
                moved++;
            }
            frames.add(rectObject("ai-org-frame-" + UUID.randomUUID(), boxLeft, boxTop, boxW, boxH,
                    "rgba(52,152,219,0.05)", "#cfdae6", 1, 10));
            if (!titleDuplicated) {
                labels.add(textObject("ai-org-label-" + UUID.randomUUID(), groupName,
                        boxLeft + GROUP_PAD, boxTop + 7, 18, "#2471a3"));
                usedLabels.add(groupName);
                // 标题此时还没加入画布对象列表，单独记录为标签避让障碍
                labelObstacles.add(new double[]{boxLeft + GROUP_PAD, boxTop + 7,
                        estimateTextWidth(groupName, 18), 18 * 1.3});
            }
        }
        if (moved == 0) {
            throw BizException.badRequest("整理方案中没有可移动的对象");
        }
        // 逻辑关系连线：所有对象排布完成后再按最终中心点生成
        List<Object> relationLines = new ArrayList<>();
        List<Object> relationLabels = new ArrayList<>();
        int relationCount = 0;
        for (Map<String, Object> relation : relations) {
            Map<String, Object> from = CanvasContextExtractor.findById(content, String.valueOf(relation.get("fromId")));
            Map<String, Object> to = CanvasContextExtractor.findById(content, String.valueOf(relation.get("toId")));
            if (from == null || to == null) {
                continue;
            }
            double[] fc = objectCenter(from);
            double[] tc = objectCenter(to);
            // 连线从对象边缘出发，避免穿过文字/图形中心
            double[] start = edgePoint(from, fc, tc);
            double[] end = edgePoint(to, tc, fc);
            if (Math.hypot(end[0] - start[0], end[1] - start[1]) < 1) {
                continue;
            }
            // 直线若会穿过其他对象，则绕到对象上方/下方走折线，避免线压在文字上
            List<double[]> path = routeRelation(content, from, to, start, end);
            double arrowX = start[0];
            double arrowY = start[1];
            for (int s = 0; s + 1 < path.size(); s++) {
                double[] p1 = path.get(s);
                double[] p2 = path.get(s + 1);
                if (Math.hypot(p2[0] - p1[0], p2[1] - p1[1]) < 1) {
                    continue;
                }
                relationLines.add(lineObject("ai-org-line-" + UUID.randomUUID(), p1, p2, "#2e86c1", 2.5));
                arrowX = p2[0];
                arrowY = p2[1];
            }
            double[] beforeLast = path.get(path.size() - 2);
            double adx = arrowX - beforeLast[0];
            double ady = arrowY - beforeLast[1];
            double alen = Math.hypot(adx, ady);
            if (alen < 1) {
                continue;
            }
            relationLines.add(triangleObject("ai-org-arrow-" + UUID.randomUUID(),
                    arrowX - adx / alen * 9, arrowY - ady / alen * 9,
                    Math.toDegrees(Math.atan2(ady, adx)) + 90, "#2e86c1"));
            String label = CanvasContextExtractor.str(relation.get("label"));
            if (label != null && !label.isBlank()) {
                String normalized = label.trim();
                // 相同关系标签只显示一次（如多条“属于”），避免画布上重复文字
                if (!usedLabels.contains(normalized)) {
                    double[] lp = relationLabelPosition(content, path, normalized, 11, labelObstacles);
                    if (lp != null) {
                        Map<String, Object> labelObj = textObject("ai-org-rel-label-" + UUID.randomUUID(),
                                normalized, lp[0], lp[1], 11, "#5d6d7e");
                        // 白色半透明底，避免与连线/相邻文字视觉混在一起
                        labelObj.put("backgroundColor", "rgba(255,255,255,0.85)");
                        relationLabels.add(labelObj);
                        usedLabels.add(normalized);
                        labelObstacles.add(new double[]{lp[0], lp[1],
                                Math.max(24, textEm(normalized) * 11), 11 * 1.3});
                    }
                }
            }
            relationCount++;
        }
        // 层次：分组框（最底）→ 关系连线/箭头 → 原始对象 → 分组标题/关系标签（最上），
        // 连线不压在文字/图形上，标签带底色浮在最上层
        List<Object> below = new ArrayList<>();
        below.addAll(frames);
        below.addAll(relationLines);
        objects.addAll(0, below);
        objects.addAll(labels);
        objects.addAll(relationLabels);

        whiteboardMapper.updateContent(req.boardId(), content);
        collaborationService.notifyReload(req.boardId());
        log.info("AI 整理已应用: boardId={}, user={}, moved={}, groups={}, relations={}",
                req.boardId(), userId, moved, groups.size(), relationCount);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("moved", moved);
        result.put("groups", groups.size());
        result.put("relations", relationCount);
        result.put("annotations", frames.size() + labels.size() + relationLines.size() + relationLabels.size());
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
        // 逻辑关系校验：端点必须是白板内真实对象、不能自连、去重、最多 20 条
        List<Map<String, Object>> relations = new ArrayList<>();
        Object relationsObj = raw.get("relations");
        if (relationsObj instanceof List<?> relationList) {
            Set<String> seen = new HashSet<>();
            for (Object r : relationList) {
                if (relations.size() >= MAX_ORGANIZE_RELATIONS) {
                    break;
                }
                if (!(r instanceof Map<?, ?> rm)) {
                    continue;
                }
                String fromId = rm.get("fromId") == null ? null : String.valueOf(rm.get("fromId"));
                String toId = rm.get("toId") == null ? null : String.valueOf(rm.get("toId"));
                if (fromId == null || toId == null || fromId.equals(toId)) {
                    continue;
                }
                if (!seen.add(fromId + "->" + toId)) {
                    continue;
                }
                if (CanvasContextExtractor.findById(content, fromId) == null
                        || CanvasContextExtractor.findById(content, toId) == null) {
                    continue;
                }
                Map<String, Object> relation = new LinkedHashMap<>();
                relation.put("fromId", fromId);
                relation.put("toId", toId);
                relation.put("label", strOr(rm.get("label"), ""));
                relations.add(relation);
            }
        }
        Map<String, Object> plan = new LinkedHashMap<>();
        plan.put("groups", groups);
        plan.put("relations", relations);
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

    /**
     * 估算文本宽度（以 em 计）：ASCII 约 0.6em，中文/全角约 1em。
     */
    private static double textEm(String text) {
        double em = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\n' || c == '\r') {
                continue;
            }
            em += c < 128 ? 0.6 : 1.0;
        }
        return Math.max(1.0, em);
    }

    private static double estimateTextWidth(String text, double fontSize) {
        return Math.max(40, textEm(text) * fontSize);
    }

    private static double[] objectSize(Map<String, Object> obj) {
        double width = Math.max(0, CanvasContextExtractor.num(obj.get("width")) * scaleOf(obj.get("scaleX")));
        double height = Math.max(0, CanvasContextExtractor.num(obj.get("height")) * scaleOf(obj.get("scaleY")));
        if ((width <= 0 || height <= 0)) {
            String text = CanvasContextExtractor.str(obj.get("text"));
            if (text != null && !text.isBlank()) {
                double fontSize = CanvasContextExtractor.num(obj.get("fontSize"));
                if (fontSize <= 0) {
                    fontSize = 16;
                }
                String[] lines = text.split("\n", -1);
                double maxEm = 0;
                for (String line : lines) {
                    maxEm = Math.max(maxEm, textEm(line));
                }
                if (width <= 0) {
                    width = Math.max(40, maxEm * fontSize);
                }
                if (height <= 0) {
                    height = Math.max(fontSize * 1.3, lines.length * fontSize * 1.3);
                }
            }
        }
        // 无尺寸信息的对象（如外部导入的 JSON）给一个保守尺寸，避免全部叠在同一格
        if (width <= 0) {
            width = 60;
        }
        if (height <= 0) {
            height = 24;
        }
        return new double[]{width, height};
    }

    /**
     * 计算从对象中心朝目标点方向、与对象包围盒边界的交点（连线起止点）。
     */
    private static double[] edgePoint(Map<String, Object> obj, double[] center, double[] toward) {
        double[] corner = objectTopLeft(obj);
        double[] size = objectSize(obj);
        double dx = toward[0] - center[0];
        double dy = toward[1] - center[1];
        if (Math.abs(dx) < 1e-6 && Math.abs(dy) < 1e-6) {
            return center;
        }
        double tMin = Double.POSITIVE_INFINITY;
        if (Math.abs(dx) > 1e-6) {
            double boundaryX = dx > 0 ? corner[0] + size[0] : corner[0];
            double t = (boundaryX - center[0]) / dx;
            if (t > 0) {
                tMin = Math.min(tMin, t);
            }
        }
        if (Math.abs(dy) > 1e-6) {
            double boundaryY = dy > 0 ? corner[1] + size[1] : corner[1];
            double t = (boundaryY - center[1]) / dy;
            if (t > 0) {
                tMin = Math.min(tMin, t);
            }
        }
        if (!Double.isFinite(tMin)) {
            return center;
        }
        tMin = Math.min(tMin, 1.0);
        return new double[]{center[0] + dx * tMin, center[1] + dy * tMin};
    }

    /**
     * 为关系标签找一个不压住任何对象的位置：沿连线（可能是折线）的每一段尝试多个比例点与法向偏移，
     * 返回标签左上角坐标（优先较长的线段，且需在画布内）；找不到空位返回 null（宁可不显示也不压字）。
     */
    private static double[] relationLabelPosition(Map<String, Object> content, List<double[]> path,
                                                  String label, int fontSize, List<double[]> extraObstacles) {
        double width = Math.max(24, textEm(label) * fontSize);
        double height = fontSize * 1.3;
        List<double[]> segs = new ArrayList<>();
        for (int s = 0; s + 1 < path.size(); s++) {
            double[] a = path.get(s);
            double[] b = path.get(s + 1);
            double len = Math.hypot(b[0] - a[0], b[1] - a[1]);
            if (len >= 16) {
                segs.add(new double[]{a[0], a[1], b[0], b[1], len});
            }
        }
        segs.sort((p, q) -> Double.compare(q[4], p[4]));
        double[] ratios = {0.5, 0.35, 0.65, 0.2, 0.8, 0.1, 0.9};
        double[] offsets = {10, -10, 18, -18, 28, -28, 38, -38, 48, -48, 58, -58};
        for (double[] seg : segs) {
            double dx = seg[2] - seg[0];
            double dy = seg[3] - seg[1];
            double len = seg[4];
            double nx = -dy / len;
            double ny = dx / len;
            for (double ratio : ratios) {
                for (double offset : offsets) {
                    double px = seg[0] + dx * ratio + nx * offset;
                    double py = seg[1] + dy * ratio + ny * offset;
                    double left = px - width / 2;
                    double top = py - height / 2;
                    boolean insideCanvas = left >= 0 && top >= 0 && left + width <= 1200 && top + height <= 800;
                    if (insideCanvas && !labelOverlapsAnyObject(content, left, top, width, height, extraObstacles)) {
                        return new double[]{left, top};
                    }
                }
            }
        }
        return null;
    }

    /**
     * 关系连线避障：若两点直线会穿过其他对象，则改走“起点向上/下 → 水平 → 终点向下/上”的折线绕开。
     */
    private static List<double[]> routeRelation(Map<String, Object> content, Map<String, Object> from,
                                                Map<String, Object> to, double[] start, double[] end) {
        double[] blocking = blockingObstacleRange(content, from, to, start, end);
        if (blocking == null) {
            return List.of(start, end);
        }
        double laneAbove = blocking[0] - 16;
        double laneBelow = blocking[1] + 16;
        for (double lane : new double[]{laneAbove, laneBelow}) {
            if (lane < 6 || lane > 794) {
                continue;
            }
            List<double[]> path = List.of(start,
                    new double[]{start[0], lane},
                    new double[]{end[0], lane},
                    end);
            if (!pathBlocked(content, from, to, path)) {
                return path;
            }
        }
        return List.of(start, end);
    }

    private static boolean pathBlocked(Map<String, Object> content, Map<String, Object> from,
                                       Map<String, Object> to, List<double[]> path) {
        for (int s = 0; s + 1 < path.size(); s++) {
            double[] a = path.get(s);
            double[] b = path.get(s + 1);
            if (Math.hypot(b[0] - a[0], b[1] - a[1]) < 1) {
                continue;
            }
            if (blockingObstacleRange(content, from, to, a, b) != null) {
                return true;
            }
        }
        return false;
    }

    /** 返回与线段相交的障碍对象的纵向范围 [minTop, maxBottom]，无相交返回 null */
    private static double[] blockingObstacleRange(Map<String, Object> content, Map<String, Object> from,
                                                  Map<String, Object> to, double[] a, double[] b) {
        double minTop = Double.POSITIVE_INFINITY;
        double maxBottom = Double.NEGATIVE_INFINITY;
        double margin = 4;
        for (Map<String, Object> obj : CanvasContextExtractor.objects(content)) {
            if (CanvasContextExtractor.isAnnotation(obj) || obj == from || obj == to) {
                continue;
            }
            double[] corner = objectTopLeft(obj);
            double[] size = objectSize(obj);
            double left = corner[0] - margin;
            double top = corner[1] - margin;
            double right = corner[0] + size[0] + margin;
            double bottom = corner[1] + size[1] + margin;
            if (segmentIntersectsBox(a[0], a[1], b[0], b[1], left, top, right, bottom)) {
                minTop = Math.min(minTop, corner[1]);
                maxBottom = Math.max(maxBottom, corner[1] + size[1]);
            }
        }
        if (!Double.isFinite(minTop)) {
            return null;
        }
        return new double[]{minTop, maxBottom};
    }

    /** 线段与轴对齐矩形是否相交（Liang–Barsky 裁剪） */
    private static boolean segmentIntersectsBox(double x1, double y1, double x2, double y2,
                                                double left, double top, double right, double bottom) {
        double dx = x2 - x1;
        double dy = y2 - y1;
        double[] p = {-dx, dx, -dy, dy};
        double[] q = {x1 - left, right - x1, y1 - top, bottom - y1};
        double t0 = 0;
        double t1 = 1;
        for (int i = 0; i < 4; i++) {
            if (Math.abs(p[i]) < 1e-9) {
                if (q[i] < 0) {
                    return false;
                }
            } else {
                double t = q[i] / p[i];
                if (p[i] < 0) {
                    if (t > t1) {
                        return false;
                    }
                    if (t > t0) {
                        t0 = t;
                    }
                } else {
                    if (t < t0) {
                        return false;
                    }
                    if (t < t1) {
                        t1 = t;
                    }
                }
            }
        }
        return true;
    }

    private static boolean labelOverlapsAnyObject(Map<String, Object> content, double left, double top,
                                                  double width, double height, List<double[]> extraObstacles) {
        double margin = 4;
        for (Map<String, Object> obj : CanvasContextExtractor.objects(content)) {
            // 标注中只有分组标题（ai-org-label-）需要作为标签避让障碍；框/线/箭头/关系标签不算
            if (CanvasContextExtractor.isAnnotation(obj)
                    && !String.valueOf(obj.get("id")).startsWith("ai-org-label-")) {
                continue;
            }
            double[] corner = objectTopLeft(obj);
            double[] size = objectSize(obj);
            boolean overlapX = left - margin < corner[0] + size[0] && left + width + margin > corner[0];
            boolean overlapY = top - margin < corner[1] + size[1] && top + height + margin > corner[1];
            if (overlapX && overlapY) {
                return true;
            }
        }
        for (double[] box : extraObstacles) {
            boolean overlapX = left - margin < box[0] + box[2] && left + width + margin > box[0];
            boolean overlapY = top - margin < box[1] + box[3] && top + height + margin > box[1];
            if (overlapX && overlapY) {
                return true;
            }
        }
        return false;
    }

    /**
     * 自动避让组间重叠：以 AI 给出的目标位置为起点，若与已放置的分组框重叠，
     * 则向下（必要时换到右侧列）移动，直到不重叠。
     */
    private static double[] resolveBoxPosition(List<double[]> placed, double x, double y,
                                               double width, double height) {
        final double gap = 24;
        final double min = 20;
        final double maxRight = 1200 - min;
        final double maxBottom = 800 - min;
        // 先尽量放进画布范围
        if (width <= maxRight - min) {
            x = Math.min(Math.max(x, min), maxRight - width);
        } else {
            x = min;
        }
        if (height <= maxBottom - min) {
            y = Math.min(Math.max(y, min), maxBottom - height);
        } else {
            y = min;
        }
        for (int attempt = 0; attempt < 80; attempt++) {
            double[] hit = null;
            for (double[] p : placed) {
                boolean overlapX = x < p[0] + p[2] + gap && x + width + gap > p[0];
                boolean overlapY = y < p[1] + p[3] + gap && y + height + gap > p[1];
                if (overlapX && overlapY) {
                    hit = p;
                    break;
                }
            }
            if (hit == null) {
                break;
            }
            // 优先放到冲突组下方；下方放不下则换到其右侧列
            double belowY = hit[1] + hit[3] + gap;
            if (belowY + height <= maxBottom) {
                y = belowY;
            } else {
                double rightX = hit[0] + hit[2] + gap;
                if (rightX + width <= maxRight) {
                    x = rightX;
                    y = min;
                } else {
                    y = belowY;
                }
            }
        }
        return new double[]{x, y};
    }

    private static double[] objectCenter(Map<String, Object> obj) {
        double[] corner = objectTopLeft(obj);
        double[] size = objectSize(obj);
        return new double[]{corner[0] + size[0] / 2, corner[1] + size[1] / 2};
    }

    @SuppressWarnings("unchecked")
    private static List<Object> objectsList(Map<String, Object> content) {
        Object value = content.get("objects");
        if (value instanceof List<?> list) {
            return (List<Object>) list;
        }
        List<Object> list = new ArrayList<>();
        content.put("objects", list);
        return list;
    }

    /** 生成分组框 Fabric JSON（不参与交互，置于最底层） */
    private static Map<String, Object> rectObject(String id, double left, double top, double width, double height,
                                                  String fill, String stroke, double strokeWidth, double radius) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", "rect");
        m.put("id", id);
        m.put("left", round1(left));
        m.put("top", round1(top));
        m.put("width", round1(width));
        m.put("height", round1(height));
        m.put("fill", fill);
        m.put("stroke", stroke);
        m.put("strokeWidth", strokeWidth);
        m.put("rx", radius);
        m.put("ry", radius);
        m.put("selectable", false);
        m.put("evented", false);
        return m;
    }

    /** 生成文本标注 Fabric JSON（分组标题、关系标签） */
    private static Map<String, Object> textObject(String id, String text, double left, double top,
                                                  int fontSize, String fill) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", "i-text");
        m.put("id", id);
        m.put("text", text);
        m.put("left", round1(left));
        m.put("top", round1(top));
        m.put("fontSize", fontSize);
        m.put("fill", fill);
        m.put("fontFamily", "Microsoft Yahei, sans-serif");
        m.put("selectable", true);
        return m;
    }

    /** 生成关系连线（Fabric Line 的 x1..y2 为相对中心的局部坐标） */
    private static Map<String, Object> lineObject(String id, double[] from, double[] to,
                                                  String stroke, double strokeWidth) {
        double width = Math.abs(to[0] - from[0]);
        double height = Math.abs(to[1] - from[1]);
        double x1 = from[0] <= to[0] ? -width / 2 : width / 2;
        double x2 = -x1;
        double y1 = from[1] <= to[1] ? -height / 2 : height / 2;
        double y2 = -y1;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", "line");
        m.put("id", id);
        m.put("x1", round1(x1));
        m.put("y1", round1(y1));
        m.put("x2", round1(x2));
        m.put("y2", round1(y2));
        m.put("width", round1(width));
        m.put("height", round1(height));
        m.put("left", round1((from[0] + to[0]) / 2));
        m.put("top", round1((from[1] + to[1]) / 2));
        m.put("originX", "center");
        m.put("originY", "center");
        m.put("stroke", stroke);
        m.put("strokeWidth", strokeWidth);
        m.put("selectable", true);
        return m;
    }

    /** 生成关系箭头（三角形，默认朝上，旋转到连线方向） */
    private static Map<String, Object> triangleObject(String id, double centerX, double centerY,
                                                      double angleDeg, String fill) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", "triangle");
        m.put("id", id);
        m.put("left", round1(centerX));
        m.put("top", round1(centerY));
        m.put("width", 16);
        m.put("height", 16);
        m.put("fill", fill);
        m.put("angle", round1(angleDeg));
        m.put("originX", "center");
        m.put("originY", "center");
        m.put("selectable", false);
        m.put("evented", false);
        return m;
    }
}
