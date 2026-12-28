package com.mirai.whiteboard.ai;

import com.mirai.whiteboard.ai.CanvasContextExtractor.CanvasContext;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 画布上下文提取：只保留有意义的信息，不把路径细节塞给模型。
 */
class CanvasContextExtractorTest {

    private final CanvasContextExtractor extractor = new CanvasContextExtractor();

    private Map<String, Object> obj(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            m.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        return m;
    }

    @Test
    void extractsTextObjectsAndIgnoresPathDetails() {
        Map<String, Object> content = new LinkedHashMap<>();
        List<Object> objects = new ArrayList<>();
        objects.add(obj("type", "i-text", "text", "核心目标：上线 MVP", "left", 100, "top", 80, "id", "t1"));
        objects.add(obj("type", "rect", "left", 200, "top", 200, "id", "r1"));
        objects.add(obj("type", "path", "left", 50, "top", 50, "id", "p1",
                "path", List.of(List.of("M", 1, 2), List.of("L", 3.456789, 4.56789))));
        content.put("objects", objects);

        CanvasContext ctx = extractor.extract(content);
        assertThat(ctx.objectCount()).isEqualTo(3);
        assertThat(ctx.typeCounts()).containsEntry("i-text", 1).containsEntry("rect", 1).containsEntry("path", 1);
        assertThat(ctx.text())
                .contains("核心目标：上线 MVP")
                .contains("id=t1")
                .contains("[path] 手绘线条")
                .contains("id=p1");
        // 路径坐标细节不应出现
        assertThat(ctx.text()).doesNotContain("3.456789");
        assertThat(ctx.text()).doesNotContain("\"path\"");
    }

    @Test
    void handlesEmptyAndNullContentSafely() {
        assertThat(extractor.extract(null).objectCount()).isZero();
        assertThat(extractor.extract(Map.of()).text()).isEmpty();
        assertThat(extractor.extract(Map.of("objects", "not-a-list")).objectCount()).isZero();
    }

    @Test
    void compactObjectsProvideFallbackIds() {
        Map<String, Object> content = new LinkedHashMap<>();
        content.put("objects", List.of(
                obj("type", "i-text", "text", "无id文本", "left", 10, "top", 20),
                obj("type", "rect", "left", 30, "top", 40, "id", "custom-id")));
        var compact = extractor.compactObjects(content, 10);
        assertThat(compact).hasSize(2);
        assertThat(compact.get(0).get("id")).isEqualTo("idx-0");
        assertThat(compact.get(0).get("text")).isEqualTo("无id文本");
        assertThat(compact.get(1).get("id")).isEqualTo("custom-id");
    }

    @Test
    void findByIdSupportsFallbackIndexIds() {
        Map<String, Object> content = new LinkedHashMap<>();
        content.put("objects", List.of(
                obj("type", "rect", "left", 1, "top", 1, "id", "a"),
                obj("type", "rect", "left", 2, "top", 2)));
        assertThat(CanvasContextExtractor.findById(content, "a")).isNotNull();
        assertThat(CanvasContextExtractor.findById(content, "idx-1")).isNotNull();
        assertThat(CanvasContextExtractor.findById(content, "nope")).isNull();
    }

    @Test
    void textIsTruncatedToBudget() {
        Map<String, Object> content = new LinkedHashMap<>();
        List<Object> objects = new ArrayList<>();
        for (int i = 0; i < 60; i++) {
            objects.add(obj("type", "i-text", "text", "长文本".repeat(40) + i, "left", i, "top", i, "id", "t" + i));
        }
        content.put("objects", objects);
        CanvasContext ctx = extractor.extract(content);
        assertThat(ctx.text().length()).isLessThanOrEqualTo(CanvasContextExtractor.MAX_TEXT_CHARS + 100);
        assertThat(ctx.text()).contains("省略");
    }
}
