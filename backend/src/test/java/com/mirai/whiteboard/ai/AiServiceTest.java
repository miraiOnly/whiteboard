package com.mirai.whiteboard.ai;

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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * AI 业务单元测试：总结解析、问答上下文、导图校验、生成内容约束、整理预览与应用。
 * 模型调用被 Mock，重点验证后端对模型输出的结构校验（不信任模型输出）。
 */
class AiServiceTest {

    private final AiClient aiClient = mock(AiClient.class);
    private final AiRateLimiter rateLimiter = mock(AiRateLimiter.class);
    private final WhiteboardMapper whiteboardMapper = mock(WhiteboardMapper.class);
    private final PermissionService permissionService = mock(PermissionService.class);
    private final CollaborationService collaborationService = mock(CollaborationService.class);
    private final CanvasContextExtractor extractor = new CanvasContextExtractor();
    private final JsonMapper jsonMapper = JsonMapper.builder().build();

    private AiService service;
    private Whiteboard board;

    private Map<String, Object> obj(String type, String text, double left, double top, String id) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", type);
        if (text != null) m.put("text", text);
        m.put("left", left);
        m.put("top", top);
        if (id != null) m.put("id", id);
        return m;
    }

    private Map<String, Object> content() {
        Map<String, Object> c = new LinkedHashMap<>();
        List<Object> objects = new ArrayList<>();
        objects.add(obj("i-text", "Java 学习计划", 10, 20, "o1"));
        objects.add(obj("rect", null, 100, 100, "o2"));
        objects.add(obj("i-text", "部署上线", 300, 400, "o3"));
        c.put("objects", objects);
        return c;
    }

    @BeforeEach
    void setUp() {
        service = new AiService(aiClient, extractor, rateLimiter, whiteboardMapper,
                permissionService, collaborationService, jsonMapper);
        board = new Whiteboard();
        board.setBoardId("b1");
        board.setTitle("测试白板");
        board.setContent(content());
        when(whiteboardMapper.findById("b1")).thenReturn(board);
    }

    @Test
    void summarizeParsesStructuredResult() {
        when(aiClient.chat(anyList(), eq(true))).thenReturn(
                "{\"title\":\"Java 学习计划\",\"keyPoints\":[\"学习\",\"实践\"],\"conclusion\":\"先学后练\",\"todos\":[\"完成练习\"]}");

        Map<String, Object> result = service.summarize(new AiBoardRequest("b1", null), 1L);

        assertThat(result.get("title")).isEqualTo("Java 学习计划");
        assertThat(result.get("keyPoints")).isEqualTo(List.of("学习", "实践"));
        assertThat(result.get("conclusion")).isEqualTo("先学后练");
        assertThat(result.get("todos")).isEqualTo(List.of("完成练习"));
        assertThat(result.get("objectCount")).isEqualTo(3);
        verify(rateLimiter).check(1L);
        verify(permissionService).requireViewer("b1", 1L, null);
    }

    @Test
    void summarizeFallsBackWhenModelReturnsNonJson() {
        when(aiClient.chat(anyList(), eq(true))).thenReturn("这不是JSON");
        assertThatThrownBy(() -> service.summarize(new AiBoardRequest("b1", null), 1L))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("JSON");
    }

    @SuppressWarnings("unchecked")
    @Test
    void chatIncludesBoardContextAndLimitsHistory() {
        when(aiClient.chat(anyList(), eq(false))).thenReturn("结合白板的回答");
        List<Map<String, String>> history = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            history.add(Map.of("role", i % 2 == 0 ? "user" : "assistant", "content", "历史" + i));
        }
        history.add(Map.of("role", "system", "content", "应被过滤"));
        history.add(Map.of("role", "user", "content", "x".repeat(5000)));

        Map<String, Object> result = service.chat(
                new AiChatRequest("b1", "白板讲了什么？", history, null), 1L);

        assertThat(result.get("reply")).isEqualTo("结合白板的回答");
        ArgumentCaptor<List<Map<String, String>>> captor = ArgumentCaptor.forClass(List.class);
        verify(aiClient).chat(captor.capture(), eq(false));
        List<Map<String, String>> sent = captor.getValue();
        assertThat(sent.get(0).get("role")).isEqualTo("system");
        assertThat(sent.get(0).get("content")).contains("Java 学习计划").contains("部署上线");
        assertThat(sent.get(sent.size() - 1)).containsEntry("role", "user").containsEntry("content", "白板讲了什么？");
        // 历史最多 8 条，且非法角色/超长内容被过滤或截断
        long historyCount = sent.stream().filter(m -> String.valueOf(m.get("content")).startsWith("历史")).count();
        assertThat(historyCount).isBetween(1L, 8L);
        assertThat(sent).noneMatch(m -> "system".equals(m.get("role")) && "应被过滤".equals(m.get("content")));
    }

    @Test
    void mindmapValidationFixesInvalidParentsAndDuplicates() {
        when(aiClient.chat(anyList(), eq(true))).thenReturn("""
                {"nodes":[
                  {"id":"n1","text":"根节点","parentId":null},
                  {"id":"n2","text":"子节点","parentId":"n1"},
                  {"id":"n3","text":"自环","parentId":"n3"},
                  {"id":"n4","text":"父不存在","parentId":"ghost"},
                  {"id":"n1","text":"重复id","parentId":"n1"}
                ]}""");

        Map<String, Object> result = service.mindmap(new AiTopicRequest("b1", "Java 路线", null), 1L);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> nodes = (List<Map<String, Object>>) result.get("nodes");

        assertThat(nodes).hasSize(5);
        // id 唯一
        assertThat(nodes.stream().map(n -> n.get("id")).distinct().count()).isEqualTo(5);
        Map<String, Object> selfLoop = nodes.stream().filter(n -> "自环".equals(n.get("text"))).findFirst().orElseThrow();
        assertThat(selfLoop.get("parentId")).isEqualTo("n1");
        Map<String, Object> missingParent = nodes.stream().filter(n -> "父不存在".equals(n.get("text"))).findFirst().orElseThrow();
        assertThat(missingParent.get("parentId")).isEqualTo("n1");
    }

    @Test
    void generateFiltersInvalidKindsAndClampsValues() {
        when(aiClient.chat(anyList(), eq(true))).thenReturn("""
                {"title":"生成结果","objects":[
                  {"kind":"sticky","text":"超大极端值","x":5000,"y":5000,"width":999,"height":999,"color":"red"},
                  {"kind":"weird","text":"非法类型"},
                  {"kind":"shape","text":"步骤一","x":100,"y":100},
                  {"kind":"shape","text":"步骤二","x":400,"y":100},
                  {"kind":"line","fromIndex":0,"toIndex":1},
                  {"kind":"text","text":"说明","x":20,"y":30}
                ]}""");

        Map<String, Object> result = service.generate(
                new AiGenerateRequest("b1", "flow", "画一个流程图", null), 1L);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> objects = (List<Map<String, Object>>) result.get("objects");

        assertThat(result.get("title")).isEqualTo("生成结果");
        assertThat(objects).hasSize(5);
        Map<String, Object> sticky = objects.get(0);
        assertThat(sticky.get("x")).isEqualTo(1600.0);
        assertThat(sticky.get("y")).isEqualTo(900.0);
        assertThat(sticky.get("width")).isEqualTo(300.0);
        assertThat(sticky.get("height")).isEqualTo(200.0);
        assertThat(sticky.get("color")).isEqualTo("#f1c40f");
        assertThat(objects.stream().noneMatch(o -> "weird".equals(o.get("kind")))).isTrue();
        Map<String, Object> line = objects.stream().filter(o -> "line".equals(o.get("kind"))).findFirst().orElseThrow();
        assertThat(line.get("fromIndex")).isEqualTo(0);
        assertThat(line.get("toIndex")).isEqualTo(1);
    }

    @Test
    void organizeValidatesObjectIdsAgainstActualBoard() {
        when(aiClient.chat(anyList(), eq(true))).thenReturn("""
                {"groups":[
                  {"name":"学习","objectIds":["o1","o2","ghost"],"targetLeft":80,"targetTop":80},
                  {"name":"上线","objectIds":["o1","o3"],"targetLeft":900,"targetTop":700}
                ],
                "relations":[
                  {"fromId":"o1","toId":"o2","label":"包含"},
                  {"fromId":"o2","toId":"o2","label":"自连"},
                  {"fromId":"o1","toId":"o2","label":"重复"},
                  {"fromId":"ghost","toId":"o1","label":"无效"},
                  {"fromId":"o2","toId":"o3","label":"影响"}
                ],
                "note":"按主题分组"}""");

        Map<String, Object> plan = service.organize(new AiBoardRequest("b1", null), 1L);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> groups = (List<Map<String, Object>>) plan.get("groups");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> relations = (List<Map<String, Object>>) plan.get("relations");

        assertThat(groups).hasSize(2);
        assertThat((List<String>) groups.get(0).get("objectIds")).containsExactly("o1", "o2");
        // "ghost" 被过滤，o1 不能同时出现在两个分组
        assertThat((List<String>) groups.get(1).get("objectIds")).containsExactly("o3");
        // 关系：自连/重复/不存在端点被过滤
        assertThat(relations).hasSize(2);
        assertThat(relations.get(0)).containsEntry("fromId", "o1").containsEntry("toId", "o2").containsEntry("label", "包含");
        assertThat(relations.get(1)).containsEntry("fromId", "o2").containsEntry("toId", "o3").containsEntry("label", "影响");
        assertThat(plan.get("note")).isEqualTo("按主题分组");
        assertThat(plan.get("boardId")).isEqualTo("b1");
    }

    @Test
    @SuppressWarnings("unchecked")
    void applyOrganizeGridLayoutAndGroupAnnotations() {
        Map<String, Object> plan = new LinkedHashMap<>();
        plan.put("groups", List.of(Map.of(
                "name", "汇总",
                "objectIds", List.of("o1", "o2"),
                "targetLeft", 500,
                "targetTop", 300)));
        plan.put("note", "整理说明");

        Map<String, Object> result = service.applyOrganize(
                new AiApplyRequest("b1", plan, null), 1L);

        assertThat(result.get("moved")).isEqualTo(2);
        assertThat(result.get("groups")).isEqualTo(1);
        assertThat(result.get("relations")).isEqualTo(0);
        assertThat(result.get("annotations")).isEqualTo(2); // 分组框 + 分组标题
        verify(collaborationService).notifyReload("b1");
        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        verify(whiteboardMapper).updateContent(eq("b1"), captor.capture());
        List<Map<String, Object>> all = CanvasContextExtractor.objects(captor.getValue());
        List<Map<String, Object>> after = all.stream()
                .filter(o -> !CanvasContextExtractor.isAnnotation(o)).toList();
        Map<String, Object> o1 = after.stream().filter(o -> "o1".equals(o.get("id"))).findFirst().orElseThrow();
        Map<String, Object> o2 = after.stream().filter(o -> "o2".equals(o.get("id"))).findFirst().orElseThrow();
        // 测试对象无宽高：o1 按文本估算（9 字×16×0.95=136.8, 高 20.8），o2 兜底 60×24；
        // 网格 2 列：maxW=136.8, maxH=24；单元格起点 (518, 352)
        assertThat(CanvasContextExtractor.num(o1.get("left"))).isEqualTo(518.0);
        assertThat(CanvasContextExtractor.num(o1.get("top"))).isEqualTo(353.6);
        // 第二列按列宽：o1 文本宽度估算 7em×16=112 → 518 + 112 + 26 = 656
        assertThat(CanvasContextExtractor.num(o2.get("left"))).isEqualTo(656.0);
        assertThat(CanvasContextExtractor.num(o2.get("top"))).isEqualTo(352.0);
        // 标注：分组框在最底层、标题在最上层
        assertThat(all.get(0).get("id").toString()).startsWith("ai-org-frame-");
        assertThat(all.stream().anyMatch(o -> String.valueOf(o.get("id")).startsWith("ai-org-label-"))).isTrue();
        assertThat(CanvasContextExtractor.isAnnotation(all.get(0))).isTrue();
    }

    @Test
    @SuppressWarnings("unchecked")
    void applyOrganizeGridLayoutWithSizeOriginAndRelations() {
        Map<String, Object> o1 = obj("i-text", "A", 100, 100, "p1");
        o1.put("width", 80);
        o1.put("height", 20);
        // origin 为中心的对象：left/top 是中心点
        Map<String, Object> o2 = obj("rect", null, 220, 160, "p2");
        o2.put("width", 120);
        o2.put("height", 30);
        o2.put("originX", "center");
        o2.put("originY", "center");
        Map<String, Object> content = new LinkedHashMap<>();
        content.put("objects", new ArrayList<Object>(List.of(o1, o2)));
        board.setContent(content);

        Map<String, Object> plan = new LinkedHashMap<>();
        plan.put("groups", List.of(Map.of(
                "name", "组",
                "objectIds", List.of("p1", "p2"),
                "targetLeft", 500,
                "targetTop", 300)));
        plan.put("relations", List.of(Map.of("fromId", "p1", "toId", "p2", "label", "依赖")));
        Map<String, Object> result = service.applyOrganize(new AiApplyRequest("b1", plan, null), 1L);

        assertThat(result.get("relations")).isEqualTo(1);
        assertThat(result.get("annotations")).isEqualTo(5); // 1 框 + 1 标题 + 1 线 + 1 箭头 + 1 关系标签
        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        verify(whiteboardMapper).updateContent(eq("b1"), captor.capture());
        List<Map<String, Object>> all = CanvasContextExtractor.objects(captor.getValue());
        List<Map<String, Object>> real = all.stream()
                .filter(o -> !CanvasContextExtractor.isAnnotation(o)).toList();
        Map<String, Object> a1 = real.stream().filter(o -> "p1".equals(o.get("id"))).findFirst().orElseThrow();
        Map<String, Object> a2 = real.stream().filter(o -> "p2".equals(o.get("id"))).findFirst().orElseThrow();
        // 按列宽/行高布局：列宽 [80,120]、行高 [30]；p1 左上角 = (500+18, 300+34+18+(30-20)/2) = (518,357)
        assertThat(CanvasContextExtractor.num(a1.get("left"))).isEqualTo(518.0);
        assertThat(CanvasContextExtractor.num(a1.get("top"))).isEqualTo(357.0);
        // p2 origin=center：包围盒左上角 = (500+18+80+26, 300+34+18) = (624,352) → 中心 (684,367)
        assertThat(CanvasContextExtractor.num(a2.get("left"))).isEqualTo(684.0);
        assertThat(CanvasContextExtractor.num(a2.get("top"))).isEqualTo(367.0);

        Map<String, Object> frame = all.stream()
                .filter(o -> String.valueOf(o.get("id")).startsWith("ai-org-frame-")).findFirst().orElseThrow();
        assertThat(CanvasContextExtractor.num(frame.get("left"))).isEqualTo(500.0);
        assertThat(CanvasContextExtractor.num(frame.get("top"))).isEqualTo(300.0);
        // boxW = 18*2 + 80 + 120 + 26 = 262；boxH = 34 + 18*2 + 30 = 100
        assertThat(CanvasContextExtractor.num(frame.get("width"))).isEqualTo(262.0);
        assertThat(CanvasContextExtractor.num(frame.get("height"))).isEqualTo(100.0);
        assertThat(frame.get("selectable")).isEqualTo(false);

        Map<String, Object> label = all.stream()
                .filter(o -> String.valueOf(o.get("id")).startsWith("ai-org-label-")).findFirst().orElseThrow();
        assertThat(label.get("text")).isEqualTo("组");
        assertThat(CanvasContextExtractor.num(label.get("left"))).isEqualTo(518.0);

        Map<String, Object> line = all.stream()
                .filter(o -> String.valueOf(o.get("id")).startsWith("ai-org-line-")).findFirst().orElseThrow();
        assertThat(line.get("type")).isEqualTo("line");
        // 连线裁到对象边缘：p1 右边缘 x=598、p2 左边缘 x=624 → 线宽 26，中点 x=611
        assertThat(CanvasContextExtractor.num(line.get("width"))).isEqualTo(26.0);
        assertThat(CanvasContextExtractor.num(line.get("left"))).isEqualTo(611.0);
        Map<String, Object> arrow = all.stream()
                .filter(o -> String.valueOf(o.get("id")).startsWith("ai-org-arrow-")).findFirst().orElseThrow();
        assertThat(arrow.get("type")).isEqualTo("triangle");
        assertThat(CanvasContextExtractor.num(arrow.get("angle"))).isEqualTo(90.0);
        Map<String, Object> relLabel = all.stream()
                .filter(o -> String.valueOf(o.get("id")).startsWith("ai-org-rel-label-")).findFirst().orElseThrow();
        assertThat(relLabel.get("text")).isEqualTo("依赖");
        assertThat(relLabel.get("backgroundColor")).isEqualTo("rgba(255,255,255,0.85)");

        // 层次：分组框 → 关系连线/箭头 → 原始对象 → 标题/标签（线不压在文字上）
        List<String> order = all.stream().map(o -> String.valueOf(o.get("id"))).toList();
        assertThat(order.get(0)).startsWith("ai-org-frame-");
        assertThat(order.get(1)).startsWith("ai-org-line-");
        assertThat(order.get(2)).startsWith("ai-org-arrow-");
        assertThat(order.get(3)).isEqualTo("p1");
        assertThat(order.get(4)).isEqualTo("p2");
        assertThat(order.get(order.size() - 2)).startsWith("ai-org-label-");
        assertThat(order.get(order.size() - 1)).startsWith("ai-org-rel-label-");
    }

    @Test
    void applyOrganizeRoutesRelationAroundObstacle() {
        Map<String, Object> a = obj("i-text", "A", 10, 50, "ra");
        a.put("width", 80);
        a.put("height", 20);
        Map<String, Object> b = obj("i-text", "B", 200, 50, "rb");
        b.put("width", 80);
        b.put("height", 20);
        Map<String, Object> c = obj("i-text", "C", 400, 50, "rc");
        c.put("width", 80);
        c.put("height", 20);
        Map<String, Object> content = new LinkedHashMap<>();
        content.put("objects", new ArrayList<Object>(List.of(a, b, c)));
        board.setContent(content);

        Map<String, Object> plan = new LinkedHashMap<>();
        plan.put("groups", List.of(Map.of("name", "G", "objectIds", List.of("ra", "rb", "rc"),
                "targetLeft", 100, "targetTop", 100)));
        plan.put("relations", List.of(Map.of("fromId", "ra", "toId", "rc", "label", "关系")));
        Map<String, Object> result = service.applyOrganize(new AiApplyRequest("b1", plan, null), 1L);

        assertThat(result.get("relations")).isEqualTo(1);
        // 1 框 + 1 标题 + 3 段绕障连线 + 1 箭头 + 1 关系标签
        assertThat(result.get("annotations")).isEqualTo(7);
        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        verify(whiteboardMapper).updateContent(eq("b1"), captor.capture());
        List<Map<String, Object>> all = CanvasContextExtractor.objects(captor.getValue());
        List<Map<String, Object>> lines = all.stream()
                .filter(o -> String.valueOf(o.get("id")).startsWith("ai-org-line-")).toList();
        assertThat(lines).hasSize(3);
        // 中间水平段在对象上方：障碍顶 152 - 16 = 136，起点 198 → 终点 330（宽 132）
        assertThat(lines.stream().anyMatch(l -> CanvasContextExtractor.num(l.get("top")) == 136.0
                && CanvasContextExtractor.num(l.get("width")) == 132.0
                && CanvasContextExtractor.num(l.get("height")) == 0.0)).isTrue();
        Map<String, Object> relLabel = all.stream()
                .filter(o -> String.valueOf(o.get("id")).startsWith("ai-org-rel-label-")).findFirst().orElseThrow();
        assertThat(relLabel.get("text")).isEqualTo("关系");
        // 标签避开对象：放在线段上方（top < 136）
        assertThat(CanvasContextExtractor.num(relLabel.get("top"))).isLessThan(136.0);
    }

    @Test
    void applyOrganizeSkipsDuplicatedTitleAndRepeatedLabels() {
        Map<String, Object> t1 = obj("i-text", "操作系统", 50, 50, "t1");
        t1.put("width", 88);
        t1.put("height", 25);
        Map<String, Object> t2 = obj("i-text", "xv6", 300, 50, "t2");
        t2.put("width", 40);
        t2.put("height", 25);
        Map<String, Object> content = new LinkedHashMap<>();
        content.put("objects", new ArrayList<Object>(List.of(t1, t2)));
        board.setContent(content);

        Map<String, Object> plan = new LinkedHashMap<>();
        plan.put("groups", List.of(Map.of("name", "操作系统", "objectIds", List.of("t1", "t2"),
                "targetLeft", 100, "targetTop", 100)));
        plan.put("relations", List.of(
                Map.of("fromId", "t2", "toId", "t1", "label", "实例"),
                Map.of("fromId", "t1", "toId", "t2", "label", "实例")));
        Map<String, Object> result = service.applyOrganize(new AiApplyRequest("b1", plan, null), 1L);

        assertThat(result.get("relations")).isEqualTo(2);
        // 1 框 + 2 段直线 + 2 箭头 + 1 个关系标签（重复“实例”只显示一次）；分组标题与对象同名被跳过
        assertThat(result.get("annotations")).isEqualTo(6);
        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        verify(whiteboardMapper).updateContent(eq("b1"), captor.capture());
        List<Map<String, Object>> all = CanvasContextExtractor.objects(captor.getValue());
        assertThat(all.stream().filter(o -> String.valueOf(o.get("id")).startsWith("ai-org-frame-")).count()).isEqualTo(1);
        assertThat(all.stream().filter(o -> String.valueOf(o.get("id")).startsWith("ai-org-label-")).count()).isZero();
        assertThat(all.stream().filter(o -> String.valueOf(o.get("id")).startsWith("ai-org-rel-label-")).count()).isEqualTo(1);
        Map<String, Object> relLabel = all.stream()
                .filter(o -> String.valueOf(o.get("id")).startsWith("ai-org-rel-label-")).findFirst().orElseThrow();
        assertThat(relLabel.get("text")).isEqualTo("实例");
        // 组名与对象文字相同时不生成标题，但对象与框仍保留
        assertThat(all.stream().filter(o -> !CanvasContextExtractor.isAnnotation(o)).count()).isEqualTo(2);
    }

    @Test
    @SuppressWarnings("unchecked")
    void applyOrganizeRemovesPreviousAnnotationsOnReapply() {
        Map<String, Object> plan = new LinkedHashMap<>();
        plan.put("groups", List.of(Map.of(
                "name", "汇总",
                "objectIds", List.of("o1", "o2"),
                "targetLeft", 500,
                "targetTop", 300)));
        plan.put("relations", List.of(Map.of("fromId", "o1", "toId", "o2", "label", "包含")));

        service.applyOrganize(new AiApplyRequest("b1", plan, null), 1L);
        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        verify(whiteboardMapper).updateContent(eq("b1"), captor.capture());
        Map<String, Object> firstContent = captor.getValue();
        long firstAnnotations = CanvasContextExtractor.objects(firstContent).stream()
                .filter(CanvasContextExtractor::isAnnotation).count();
        assertThat(firstAnnotations).isEqualTo(5);

        // 用第一次应用后的内容再次应用：旧标注应被移除，不会叠加
        board.setContent(firstContent);
        service.applyOrganize(new AiApplyRequest("b1", plan, null), 1L);
        verify(whiteboardMapper, org.mockito.Mockito.times(2)).updateContent(eq("b1"), captor.capture());
        Map<String, Object> secondContent = captor.getAllValues().get(1);
        long secondAnnotations = CanvasContextExtractor.objects(secondContent).stream()
                .filter(CanvasContextExtractor::isAnnotation).count();
        assertThat(secondAnnotations).isEqualTo(5);
        List<Map<String, Object>> real = CanvasContextExtractor.objects(secondContent).stream()
                .filter(o -> !CanvasContextExtractor.isAnnotation(o)).toList();
        assertThat(real).hasSize(3); // o1, o2, o3 原始对象全部保留
    }

    @Test
    void applyOrganizeAvoidsOverlappingGroups() {
        Map<String, Object> c1 = obj("i-text", "第一组内容", 50, 50, "g1");
        c1.put("width", 100);
        c1.put("height", 40);
        Map<String, Object> c2 = obj("i-text", "第二组内容", 300, 50, "g2");
        c2.put("width", 100);
        c2.put("height", 40);
        Map<String, Object> content = new LinkedHashMap<>();
        content.put("objects", new ArrayList<Object>(List.of(c1, c2)));
        board.setContent(content);

        Map<String, Object> plan = new LinkedHashMap<>();
        plan.put("groups", List.of(
                Map.of("name", "A", "objectIds", List.of("g1"), "targetLeft", 100, "targetTop", 100),
                // 与 A 的目标区域重叠：单对象组尺寸 136×110
                Map.of("name", "B", "objectIds", List.of("g2"), "targetLeft", 150, "targetTop", 130)));

        service.applyOrganize(new AiApplyRequest("b1", plan, null), 1L);

        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        verify(whiteboardMapper).updateContent(eq("b1"), captor.capture());
        List<Map<String, Object>> frames = CanvasContextExtractor.objects(captor.getValue()).stream()
                .filter(o -> String.valueOf(o.get("id")).startsWith("ai-org-frame-")).toList();
        assertThat(frames).hasSize(2);
        assertThat(CanvasContextExtractor.num(frames.get(0).get("left"))).isEqualTo(100.0);
        assertThat(CanvasContextExtractor.num(frames.get(0).get("top"))).isEqualTo(100.0);
        // 第二组被自动下移：A 底部 210 + 间距 24 = 234
        assertThat(CanvasContextExtractor.num(frames.get(1).get("left"))).isEqualTo(150.0);
        assertThat(CanvasContextExtractor.num(frames.get(1).get("top"))).isEqualTo(234.0);
        // 两组框不再重叠
        assertThat(CanvasContextExtractor.num(frames.get(1).get("top")))
                .isGreaterThan(CanvasContextExtractor.num(frames.get(0).get("top"))
                        + CanvasContextExtractor.num(frames.get(0).get("height")));
    }

    @Test
    void applyOrganizeRejectsPlanWithoutKnownObjects() {
        Map<String, Object> plan = Map.of("groups", List.of(Map.of(
                "name", "无效", "objectIds", List.of("ghost1", "ghost2"),
                "targetLeft", 100, "targetTop", 100)));
        assertThatThrownBy(() -> service.applyOrganize(new AiApplyRequest("b1", plan, null), 1L))
                .isInstanceOf(BizException.class)
                .extracting("code").isEqualTo(400);
    }

    @Test
    void organizeRejectsEmptyResultFromModel() {
        when(aiClient.chat(anyList(), eq(true))).thenReturn("{\"groups\":[{\"name\":\"x\",\"objectIds\":[\"ghost\"]}]}");
        assertThatThrownBy(() -> service.organize(new AiBoardRequest("b1", null), 1L))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("整理方案");
    }

    @Test
    void summarizeOnEmptyBoardStillCallsModel() {
        board.setContent(Map.of());
        when(aiClient.chat(anyList(), eq(true))).thenReturn(
                "{\"title\":\"空\",\"keyPoints\":[],\"conclusion\":\"\",\"todos\":[]}");
        Map<String, Object> result = service.summarize(new AiBoardRequest("b1", null), 1L);
        assertThat(result.get("title")).isEqualTo("空");
        ArgumentCaptor<List<Map<String, String>>> captor = ArgumentCaptor.forClass(List.class);
        verify(aiClient).chat(captor.capture(), eq(true));
        assertThat(captor.getValue().get(1).get("content")).contains("白板为空");
    }
}
