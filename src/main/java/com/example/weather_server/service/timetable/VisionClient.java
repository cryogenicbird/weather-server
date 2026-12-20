package com.example.weather_server.service.timetable;

/** 视觉模型客户端抽象，不绑定某个具体模型；实现必须自己接入 AgentBudgetService。 */
public interface VisionClient {

    boolean isConfigured();

    /** 识别图片内容；返回模型原始文本（应为 JSON 字符串）。 */
    VisionRecognition recognize(String prompt, byte[] imageBytes, String mimeType);
}
