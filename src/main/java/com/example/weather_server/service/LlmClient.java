package com.example.weather_server.service;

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
        if (llmKey == null || llmKey.isBlank()) {
            throw new IllegalStateException("未配置 LLM_API_KEY 环境变量");
        }
        Map<String, Object> body = Map.of(
            "model", llmModel,
            "temperature", 0.2,
            "messages", List.of(
                Map.of("role", "system", "content", systemPrompt),
                Map.of("role", "user", "content", userContent)));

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
            return ((String) message.get("content")).trim();
        } catch (RestClientException e) {
            throw new WeatherApiException("LLM 服务调用失败", e);
        }
    }
}
