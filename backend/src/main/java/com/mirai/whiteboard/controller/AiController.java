package com.mirai.whiteboard.controller;

import com.mirai.whiteboard.ai.AiService;
import com.mirai.whiteboard.common.ApiResponse;
import com.mirai.whiteboard.dto.AiDtos.AiApplyRequest;
import com.mirai.whiteboard.dto.AiDtos.AiBoardRequest;
import com.mirai.whiteboard.dto.AiDtos.AiChatRequest;
import com.mirai.whiteboard.dto.AiDtos.AiGenerateRequest;
import com.mirai.whiteboard.dto.AiDtos.AiTopicRequest;
import com.mirai.whiteboard.security.SecurityUtil;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/ai")
public class AiController {

    private final AiService aiService;

    public AiController(AiService aiService) {
        this.aiService = aiService;
    }

    @GetMapping("/status")
    public ApiResponse<Map<String, Object>> status() {
        return ApiResponse.ok(aiService.status());
    }

    @PostMapping("/summarize")
    public ApiResponse<Map<String, Object>> summarize(@Valid @RequestBody AiBoardRequest req) {
        return ApiResponse.ok(aiService.summarize(req, SecurityUtil.currentUser().userId()));
    }

    @PostMapping("/chat")
    public ApiResponse<Map<String, Object>> chat(@Valid @RequestBody AiChatRequest req) {
        return ApiResponse.ok(aiService.chat(req, SecurityUtil.currentUser().userId()));
    }

    @PostMapping("/mindmap")
    public ApiResponse<Map<String, Object>> mindmap(@Valid @RequestBody AiTopicRequest req) {
        return ApiResponse.ok(aiService.mindmap(req, SecurityUtil.currentUser().userId()));
    }

    @PostMapping("/generate")
    public ApiResponse<Map<String, Object>> generate(@Valid @RequestBody AiGenerateRequest req) {
        return ApiResponse.ok(aiService.generate(req, SecurityUtil.currentUser().userId()));
    }

    /** 智能整理：只生成方案，不修改白板（预览用） */
    @PostMapping("/organize")
    public ApiResponse<Map<String, Object>> organize(@Valid @RequestBody AiBoardRequest req) {
        return ApiResponse.ok(aiService.organize(req, SecurityUtil.currentUser().userId()));
    }

    /** 智能整理：用户确认后应用方案 */
    @PostMapping("/organize/apply")
    public ApiResponse<Map<String, Object>> applyOrganize(@Valid @RequestBody AiApplyRequest req) {
        return ApiResponse.ok(aiService.applyOrganize(req, SecurityUtil.currentUser().userId()));
    }
}
