package com.example.weather_server.controller;

import java.util.List;
import java.util.Map;

/** agent 对话请求：当前课表文本 + 当前周 + 最近消息（最后一条是用户最新指令） */
public record AgentRequest(
        String timetableText,
        Integer currentWeek,
        List<Map<String, String>> messages) {
}
