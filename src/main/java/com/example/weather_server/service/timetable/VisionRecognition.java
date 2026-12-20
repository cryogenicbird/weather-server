package com.example.weather_server.service.timetable;

/** VLM 一次识别的结果（内容 + usage，用于结算全局 Token 预算）。 */
public record VisionRecognition(
        String content,
        long promptTokens,
        long completionTokens,
        long totalTokens) {
}
