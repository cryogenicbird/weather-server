package com.example.weather_server.service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import com.example.weather_server.WeatherApiException;

/** 统一的 LLM 调用（DeepSeek，OpenAI 兼容协议）：课表转换与 agent 共用 */
@Service
public class LlmClient {

    private final RestClient client = RestClient.builder().build();

    @Value("${llm.api.url}")
    private String llmUrl;

    @Value("${llm.model}")
    private String llmModel;

    @Value("${llm.api.key:}")
    private String llmKey;

    /** 单轮对话：system 定角色与规则，user 给内容，返回模型输出文本 */
    public String chat(String systemPrompt, String userContent) {
        return doChat(systemPrompt, userContent, false);
    }

    /**
     * JSON 模式：DeepSeek Chat Completions 的 response_format=json_object。
     * 只保证"语法上是合法 JSON"，不保证字段/schema —— 结构校验仍需服务端做。
     */
    public String chatJson(String systemPrompt, String userContent) {
        return doChat(systemPrompt, userContent, true);
    }

    private String doChat(String systemPrompt, String userContent, boolean jsonMode) {
        if (llmKey == null || llmKey.isBlank()) {
            throw new IllegalStateException("未配置 LLM_API_KEY 环境变量");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", llmModel);
        body.put("temperature", 0.2);
        body.put("messages", List.of(
            Map.of("role", "system", "content", systemPrompt),
            Map.of("role", "user", "content", userContent)));
        if (jsonMode) {
            // 注意：DeepSeek 要求 prompt 中出现 "json" 字样（我们的提示词都包含）
            body.put("response_format", Map.of("type", "json_object"));
        }

        try {
            Map<String, Object> resp = client.post()
                .uri(llmUrl)
                .header("Authorization", "Bearer " + llmKey)
                .header("Content-Type", "application/json")
                .body(body)
                .retrieve()
                .body(Map.class);

            List<Map<String, Object>> choices =
                (List<Map<String, Object>>) resp.get("choices");
            Map<String, Object> message =
                (Map<String, Object>) choices.get(0).get("message");
            String content = (String) message.get("content");
            if (content == null || content.isBlank()) {
                // DeepSeek JSON 模式偶发返回空内容，交由上层重试
                throw new IllegalStateException("模型返回了空内容");
            }
            return content.trim();
        } catch (RestClientException e) {
            throw new WeatherApiException("LLM 服务调用失败", e);
        }
    }
}
