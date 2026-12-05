package com.example.weather_server.controller;

import java.util.List;
import java.util.Map;

/** agent 对话请求：课表 + 当前周 + 最近消息 + 用户长期记忆（本地持久，每次携带） */
public record AgentRequest(
        String timetableText,
        Integer currentWeek,
        List<Map<String, String>> messages,
        List<String> memory) {
}
