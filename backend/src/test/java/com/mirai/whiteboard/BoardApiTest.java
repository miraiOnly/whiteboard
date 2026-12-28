package com.mirai.whiteboard;

import com.mirai.whiteboard.entity.BoardShare;
import com.mirai.whiteboard.entity.Whiteboard;
import com.mirai.whiteboard.mapper.BoardShareMapper;
import com.mirai.whiteboard.mapper.WhiteboardMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 白板 CRUD、越权防护、成员权限、分享链接测试。
 */
class BoardApiTest extends ApiTestBase {

    @Autowired
    private BoardShareMapper shareMapper;

    @Autowired
    private WhiteboardMapper whiteboardMapper;

    private String createBoard(String token, String title) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/boards")
                        .header("Authorization", auth(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(Map.of("title", title))))
                .andExpect(status().isOk())
                .andReturn();
        return readJson(result).path("data").path("boardId").asText();
    }

    @Test
    void boardCrudAndOwnershipIsolation() throws Exception {
        String aliceToken = register(unique("alice"));
        String bobToken = register(unique("bob"));
        String boardId = createBoard(aliceToken, "中文标题白板");

        Map<String, Object> content = Map.of("version", "6.9.0", "objects", List.of(
                Map.of("type", "i-text", "text", "中文文本", "left", 100, "top", 80, "id", "obj-1"),
                Map.of("type", "rect", "left", 200, "top", 200, "width", 120, "height", 80, "id", "obj-2")));

        // owner 保存 + 读取
        mockMvc.perform(put("/api/boards/" + boardId + "/content")
                        .header("Authorization", auth(aliceToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(Map.of("content", content))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));

        mockMvc.perform(get("/api/boards/" + boardId).header("Authorization", auth(aliceToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.title").value("中文标题白板"))
                .andExpect(jsonPath("$.data.role").value("owner"))
                .andExpect(jsonPath("$.data.content.objects.length()").value(2))
                .andExpect(jsonPath("$.data.content.objects[0].text").value("中文文本"))
                .andExpect(jsonPath("$.data.content.objects[0].id").value("obj-1"));

        // 列表
        mockMvc.perform(get("/api/boards").header("Authorization", auth(aliceToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.boardId=='" + boardId + "')].role").value("owner"));

        // 另一个用户：看不到、读不到、改不了、删不了
        mockMvc.perform(get("/api/boards").header("Authorization", auth(bobToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.boardId=='" + boardId + "')]").isEmpty());

        mockMvc.perform(get("/api/boards/" + boardId).header("Authorization", auth(bobToken)))
                .andExpect(status().isNotFound());
        mockMvc.perform(put("/api/boards/" + boardId + "/content")
                        .header("Authorization", auth(bobToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(Map.of("content", Map.of()))))
                .andExpect(status().isNotFound());
        mockMvc.perform(delete("/api/boards/" + boardId).header("Authorization", auth(bobToken)))
                .andExpect(status().isForbidden());

        // 重命名（仅 owner）
        mockMvc.perform(put("/api/boards/" + boardId)
                        .header("Authorization", auth(bobToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(Map.of("title", "越权改名"))))
                .andExpect(status().isForbidden());

        mockMvc.perform(put("/api/boards/" + boardId)
                        .header("Authorization", auth(aliceToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(Map.of("title", "重命名后的白板"))))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/boards/" + boardId).header("Authorization", auth(aliceToken)))
                .andExpect(jsonPath("$.data.title").value("重命名后的白板"));

        // 删除
        mockMvc.perform(delete("/api/boards/" + boardId).header("Authorization", auth(aliceToken)))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/boards/" + boardId).header("Authorization", auth(aliceToken)))
                .andExpect(status().isNotFound());
    }

    @Test
    void memberRolesAreEnforcedOnServer() throws Exception {
        String ownerToken = register(unique("owner"));
        String bobName = unique("bob");
        String bobToken = register(bobName);
        String boardId = createBoard(ownerToken, "权限测试白板");

        // 添加 viewer
        mockMvc.perform(put("/api/boards/" + boardId + "/members")
                        .header("Authorization", auth(ownerToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(Map.of("username", bobName, "role", "viewer"))))
                .andExpect(status().isOk());

        // viewer 可读不可写、不可改名、不可删、不可管理成员/分享
        mockMvc.perform(get("/api/boards/" + boardId).header("Authorization", auth(bobToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.role").value("viewer"));
        mockMvc.perform(put("/api/boards/" + boardId + "/content")
                        .header("Authorization", auth(bobToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(Map.of("content", Map.of()))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(403));
        mockMvc.perform(put("/api/boards/" + boardId)
                        .header("Authorization", auth(bobToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(Map.of("title", "x"))))
                .andExpect(status().isForbidden());
        mockMvc.perform(delete("/api/boards/" + boardId).header("Authorization", auth(bobToken)))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/boards/" + boardId + "/shares")
                        .header("Authorization", auth(bobToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(Map.of("role", "viewer"))))
                .andExpect(status().isForbidden());
        mockMvc.perform(put("/api/boards/" + boardId + "/members")
                        .header("Authorization", auth(bobToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(Map.of("username", bobName, "role", "editor"))))
                .andExpect(status().isForbidden());

        // 升级为 editor：可保存，但不能改名/删除/管理
        mockMvc.perform(put("/api/boards/" + boardId + "/members")
                        .header("Authorization", auth(ownerToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(Map.of("username", bobName, "role", "editor"))))
                .andExpect(status().isOk());
        mockMvc.perform(put("/api/boards/" + boardId + "/content")
                        .header("Authorization", auth(bobToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(Map.of("content", Map.of("objects", List.of())))))
                .andExpect(status().isOk());
        mockMvc.perform(put("/api/boards/" + boardId)
                        .header("Authorization", auth(bobToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(Map.of("title", "x"))))
                .andExpect(status().isForbidden());
        mockMvc.perform(delete("/api/boards/" + boardId).header("Authorization", auth(bobToken)))
                .andExpect(status().isForbidden());

        // 成员列表
        mockMvc.perform(get("/api/boards/" + boardId + "/members").header("Authorization", auth(ownerToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2));

        // 移除成员后访问被拒绝
        MvcResult list = mockMvc.perform(get("/api/boards/" + boardId + "/members")
                        .header("Authorization", auth(ownerToken)))
                .andReturn();
        Long bobUserId = null;
        for (JsonNode m : readJson(list).path("data")) {
            if (m.path("username").asText().equals(bobName)) bobUserId = m.path("userId").asLong();
        }
        assertThat(bobUserId).isNotNull();
        mockMvc.perform(delete("/api/boards/" + boardId + "/members/" + bobUserId)
                        .header("Authorization", auth(ownerToken)))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/boards/" + boardId).header("Authorization", auth(bobToken)))
                .andExpect(status().isNotFound());

        // 不能移除自己（owner）
        MvcResult ownerList = mockMvc.perform(get("/api/boards/" + boardId + "/members")
                        .header("Authorization", auth(ownerToken)))
                .andReturn();
        Long ownerUserId = null;
        for (JsonNode m : readJson(ownerList).path("data")) {
            if (m.path("role").asText().equals("owner")) ownerUserId = m.path("userId").asLong();
        }
        assertThat(ownerUserId).isNotNull();
        mockMvc.perform(delete("/api/boards/" + boardId + "/members/" + ownerUserId)
                        .header("Authorization", auth(ownerToken)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void shareLinksWithRoleExpiryAndRevoke() throws Exception {
        String ownerToken = register(unique("sowner"));
        String boardId = createBoard(ownerToken, "分享测试白板");
        Map<String, Object> content = Map.of("version", "6.9.0", "objects", List.of(
                Map.of("type", "i-text", "text", "分享内容", "left", 10, "top", 10, "id", "s1")));
        mockMvc.perform(put("/api/boards/" + boardId + "/content")
                        .header("Authorization", auth(ownerToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(Map.of("content", content))))
                .andExpect(status().isOk());

        // viewer 分享（永久）
        MvcResult viewerShare = mockMvc.perform(post("/api/boards/" + boardId + "/shares")
                        .header("Authorization", auth(ownerToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(Map.of("role", "viewer"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.role").value("viewer"))
                .andExpect(jsonPath("$.data.expiresAt").isEmpty())
                .andReturn();
        String viewerShareId = readJson(viewerShare).path("data").path("shareId").asText();

        mockMvc.perform(get("/api/share/" + viewerShareId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.title").value("分享测试白板"))
                .andExpect(jsonPath("$.data.role").value("viewer"))
                .andExpect(jsonPath("$.data.content.objects[0].text").value("分享内容"));

        // 非法角色被校验拒绝
        mockMvc.perform(post("/api/boards/" + boardId + "/shares")
                        .header("Authorization", auth(ownerToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(Map.of("role", "admin"))))
                .andExpect(status().isBadRequest());

        // editor 分享（7 天）
        MvcResult editorShare = mockMvc.perform(post("/api/boards/" + boardId + "/shares")
                        .header("Authorization", auth(ownerToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(Map.of("role", "editor", "expiresInDays", 7))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.expiresAt").isNotEmpty())
                .andReturn();
        String editorShareId = readJson(editorShare).path("data").path("shareId").asText();

        // 非成员通过 editor 分享链接保存（携带 shareId）
        String carolToken = register(unique("carol"));
        mockMvc.perform(put("/api/boards/" + boardId + "/content")
                        .header("Authorization", auth(carolToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(Map.of("content", content, "shareId", editorShareId))))
                .andExpect(status().isOk());

        // 不带 shareId 仍被拒绝
        mockMvc.perform(put("/api/boards/" + boardId + "/content")
                        .header("Authorization", auth(carolToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(Map.of("content", content))))
                .andExpect(status().isNotFound());

        // 匿名不能通过 API 保存（没有 JWT）
        mockMvc.perform(put("/api/boards/" + boardId + "/content")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(Map.of("content", content, "shareId", editorShareId))))
                .andExpect(status().isUnauthorized());

        // 过期链接不可访问
        BoardShare expired = new BoardShare();
        expired.setShareId("expired" + System.nanoTime());
        expired.setBoardId(boardId);
        expired.setRole("viewer");
        expired.setExpiresAt(LocalDateTime.now().minusDays(1));
        shareMapper.insert(expired);
        mockMvc.perform(get("/api/share/" + expired.getShareId()))
                .andExpect(status().isNotFound());

        // 撤销
        MvcResult shares = mockMvc.perform(get("/api/boards/" + boardId + "/shares")
                        .header("Authorization", auth(ownerToken)))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(readJson(shares).path("data").size()).isGreaterThanOrEqualTo(2);
        mockMvc.perform(delete("/api/boards/" + boardId + "/shares/" + editorShareId)
                        .header("Authorization", auth(ownerToken)))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/share/" + editorShareId)).andExpect(status().isNotFound());
        mockMvc.perform(put("/api/boards/" + boardId + "/content")
                        .header("Authorization", auth(carolToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(Map.of("content", content, "shareId", editorShareId))))
                .andExpect(status().isNotFound());
    }

    @Test
    void legacyAnonymousBoardIsAdoptedByFirstUser() throws Exception {
        String username = unique("adopter");
        String token = register(username);

        String boardId = "legacy-" + System.nanoTime();
        Whiteboard legacy = new Whiteboard();
        legacy.setBoardId(boardId);
        legacy.setTitle("历史无主白板");
        legacy.setOwnerId(null);
        legacy.setContent(Map.of());
        whiteboardMapper.insert(legacy);

        mockMvc.perform(get("/api/boards/" + boardId).header("Authorization", auth(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.role").value("owner"));

        Whiteboard after = whiteboardMapper.findById(boardId);
        assertThat(after.getOwnerId()).isNotNull();
    }

    @Test
    void legacyEndpointsStillWorkWithAuth() throws Exception {
        String token = register(unique("legacy"));
        mockMvc.perform(get("/api/whiteboards")).andExpect(status().isUnauthorized());

        MvcResult created = mockMvc.perform(post("/api/whiteboard/new")
                        .header("Authorization", auth(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(Map.of("title", "旧接口白板"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.success").value(true))
                .andReturn();
        String boardId = readJson(created).path("data").path("boardId").asText();

        mockMvc.perform(post("/api/whiteboard/save")
                        .header("Authorization", auth(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(Map.of("boardId", boardId, "title", "旧接口保存",
                                "content", Map.of("objects", List.of(Map.of("type", "i-text", "text", "旧", "id", "l1")))))))
                .andExpect(status().isOk());

        MvcResult share = mockMvc.perform(get("/api/whiteboard/generate-share?boardId=" + boardId)
                        .header("Authorization", auth(token)))
                .andExpect(status().isOk())
                .andReturn();
        String shareId = readJson(share).path("data").path("shareId").asText();

        mockMvc.perform(get("/api/whiteboard/get-by-share?shareId=" + shareId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.title").value("旧接口保存"))
                .andExpect(jsonPath("$.data.role").value("viewer"));

        mockMvc.perform(delete("/api/whiteboard/" + boardId).header("Authorization", auth(token)))
                .andExpect(status().isOk());
    }
}
