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
                ],"note":"按主题分组"}""");

        Map<String, Object> plan = service.organize(new AiBoardRequest("b1", null), 1L);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> groups = (List<Map<String, Object>>) plan.get("groups");

        assertThat(groups).hasSize(2);
        assertThat((List<String>) groups.get(0).get("objectIds")).containsExactly("o1", "o2");
        // "ghost" 被过滤，o1 不能同时出现在两个分组
        assertThat((List<String>) groups.get(1).get("objectIds")).containsExactly("o3");
        assertThat(plan.get("note")).isEqualTo("按主题分组");
        assertThat(plan.get("boardId")).isEqualTo("b1");
    }

    @Test
    @SuppressWarnings("unchecked")
    void applyOrganizeMovesObjectsAndPersists() {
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
        verify(collaborationService).notifyReload("b1");
        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        verify(whiteboardMapper).updateContent(eq("b1"), captor.capture());
        List<Map<String, Object>> after = CanvasContextExtractor.objects(captor.getValue());
        Map<String, Object> o1 = after.stream().filter(o -> "o1".equals(o.get("id"))).findFirst().orElseThrow();
        Map<String, Object> o2 = after.stream().filter(o -> "o2".equals(o.get("id"))).findFirst().orElseThrow();
        // 组围盒左上角 = min(10,100), min(20,100) = (10,20) → 目标 (500,300)：位移 (+490,+280)
        assertThat(CanvasContextExtractor.num(o1.get("left"))).isEqualTo(500.0);
        assertThat(CanvasContextExtractor.num(o1.get("top"))).isEqualTo(300.0);
        assertThat(CanvasContextExtractor.num(o2.get("left"))).isEqualTo(590.0);
        assertThat(CanvasContextExtractor.num(o2.get("top"))).isEqualTo(380.0);
    }

    @Test
    @SuppressWarnings("unchecked")
    void applyOrganizeAlignsGroupBoundingBoxTopLeftWithSizeAndOrigin() {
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
        service.applyOrganize(new AiApplyRequest("b1", plan, null), 1L);

        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        verify(whiteboardMapper).updateContent(eq("b1"), captor.capture());
        List<Map<String, Object>> after = CanvasContextExtractor.objects(captor.getValue());
        // 组围盒左上角 = min(100, 220-60) = 100, min(100, 160-15) = 100 → 位移 (+400,+200)
        Map<String, Object> a1 = after.stream().filter(o -> "p1".equals(o.get("id"))).findFirst().orElseThrow();
        Map<String, Object> a2 = after.stream().filter(o -> "p2".equals(o.get("id"))).findFirst().orElseThrow();
        assertThat(CanvasContextExtractor.num(a1.get("left"))).isEqualTo(500.0);
        assertThat(CanvasContextExtractor.num(a1.get("top"))).isEqualTo(300.0);
        assertThat(CanvasContextExtractor.num(a2.get("left"))).isEqualTo(620.0);
        assertThat(CanvasContextExtractor.num(a2.get("top"))).isEqualTo(360.0);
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
