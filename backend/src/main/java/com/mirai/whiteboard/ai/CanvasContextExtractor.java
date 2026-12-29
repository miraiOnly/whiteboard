package com.mirai.whiteboard.ai;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 将 Fabric.js 画布 JSON 转换为“有意义的文本上下文”，
 * 过滤坐标/路径细节，只保留对象类型、文字内容、位置与可定位的 id。
 */
@Component
public class CanvasContextExtractor {

    public static final int MAX_TEXT_CHARS = 6000;
    public static final int MAX_OBJECTS = 150;
    /** AI 整理自动生成的标注对象（分组框/标题/连线）id 前缀 */
    public static final String ANNOTATION_PREFIX = "ai-org-";

    public record CanvasContext(String text, int objectCount, Map<String, Integer> typeCounts) {
    }

    /** 是否为 AI 整理生成的辅助标注对象 */
    public static boolean isAnnotation(Map<?, ?> obj) {
        if (obj == null) {
            return false;
        }
        Object id = obj.get("id");
        return id instanceof String s && s.startsWith(ANNOTATION_PREFIX);
    }

    @SuppressWarnings("unchecked")
    public CanvasContext extract(Map<String, Object> content) {
        List<Map<String, Object>> objects = objects(content);
        Map<String, Integer> counts = new LinkedHashMap<>();
        StringBuilder sb = new StringBuilder();
        int count = 0;
        int realCount = 0;
        for (int i = 0; i < objects.size() && count < MAX_OBJECTS; i++) {
            Map<String, Object> obj = objects.get(i);
            if (isAnnotation(obj)) {
                continue;
            }
            realCount++;
            String type = str(obj.get("type"));
            if (type == null) {
                type = "unknown";
            }
            counts.merge(type, 1, Integer::sum);
            String line = describe(obj, type, i);
            if (line != null) {
                if (sb.length() + line.length() > MAX_TEXT_CHARS) {
                    sb.append("……（其余对象省略）\n");
                    break;
                }
                sb.append(line).append('\n');
                count++;
            }
        }
        return new CanvasContext(sb.toString(), realCount, counts);
    }

    /**
     * 整理/应用时使用的紧凑对象清单：id、类型、文字、位置。
     */
    public List<Map<String, Object>> compactObjects(Map<String, Object> content, int max) {
        List<Map<String, Object>> objects = objects(content);
        List<Map<String, Object>> result = new ArrayList<>();
        for (int i = 0; i < objects.size() && result.size() < max; i++) {
            Map<String, Object> obj = objects.get(i);
            if (isAnnotation(obj)) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", idOf(obj, i));
            item.put("type", str(obj.get("type")));
            String text = str(obj.get("text"));
            if (text != null) {
                item.put("text", text.length() > 120 ? text.substring(0, 120) : text);
            }
            item.put("left", num(obj.get("left")));
            item.put("top", num(obj.get("top")));
            result.add(item);
        }
        return result;
    }

    /** 对象 id：优先 Fabric 对象上的 id 属性，否则用 "idx-<下标>" 兜底 */
    public static String idOf(Map<String, Object> obj, int index) {
        String id = str(obj.get("id"));
        return id != null && !id.isBlank() ? id : "idx-" + index;
    }

    public static Map<String, Object> findById(Map<String, Object> content, String id) {
        List<Map<String, Object>> objects = objects(content);
        for (int i = 0; i < objects.size(); i++) {
            Map<String, Object> obj = objects.get(i);
            if (isAnnotation(obj)) {
                continue;
            }
            if (id.equals(idOf(obj, i))) {
                return obj;
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    public static List<Map<String, Object>> objects(Map<String, Object> content) {
        if (content == null) {
            return List.of();
        }
        Object objects = content.get("objects");
        if (!(objects instanceof List<?> list)) {
            return List.of();
        }
        List<Map<String, Object>> result = new ArrayList<>();
        for (Object o : list) {
            if (o instanceof Map<?, ?> map) {
                result.add((Map<String, Object>) map);
            }
        }
        return result;
    }

    public static String str(Object o) {
        return o instanceof String s ? s : null;
    }

    public static double num(Object o) {
        if (o instanceof Number n) {
            return n.doubleValue();
        }
        return 0;
    }

    private String describe(Map<String, Object> obj, String type, int index) {
        String text = str(obj.get("text"));
        String id = idOf(obj, index);
        double left = num(obj.get("left"));
        double top = num(obj.get("top"));
        if ("path".equals(type)) {
            return "- [path] 手绘线条（id=" + id + "，位于(" + round(left) + "," + round(top) + ")）";
        }
        if (text != null && !text.isBlank()) {
            String preview = text.replaceAll("\\s+", " ").trim();
            if (preview.length() > 200) {
                preview = preview.substring(0, 200) + "…";
            }
            return "- [" + type + "] 文本：\"" + preview + "\"（id=" + id + "，位于(" + round(left) + "," + round(top) + ")）";
        }
        if ("image".equals(type)) {
            return "- [image] 图片（id=" + id + "，位于(" + round(left) + "," + round(top) + ")）";
        }
        if ("rect".equals(type) || "circle".equals(type) || "ellipse".equals(type)) {
            return "- [" + type + "] 图形（id=" + id + "，位于(" + round(left) + "," + round(top) + ")）";
        }
        if ("group".equals(type)) {
            return "- [group] 组合对象（id=" + id + "，位于(" + round(left) + "," + round(top) + ")）";
        }
        return "- [" + type + "]（id=" + id + "，位于(" + round(left) + "," + round(top) + ")）";
    }

    private static long round(double v) {
        return Math.round(v);
    }
}
