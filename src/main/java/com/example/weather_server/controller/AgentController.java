package com.example.weather_server.controller;

import java.util.Map;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.example.weather_server.service.TimetableAgentService;

@Tag(name = "AI 助手", description = "课表调整助手（需登录）：自然语言 → 结构化动作 → 服务端校验执行")
@RestController
public class AgentController {

    private final TimetableAgentService agentService;

    public AgentController(TimetableAgentService agentService) {
        this.agentService = agentService;
    }

    @Operation(summary = "课表对话", description = "返回 reply、actions、warnings、memoryUpdates；有变更时附带 newTimetableText（待用户确认后保存）")
    @PostMapping("/agent/chat")
    public Map<String, Object> chat(@RequestBody AgentRequest req) {
        return agentService.chat(req.timetableText(), req.currentWeek(), req.messages(), req.memory());
    }
}
