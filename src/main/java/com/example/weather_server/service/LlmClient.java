package com.example.weather_server.service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import com.example.weather_server.WeatherApiException;

/** 统一的 LLM 调用（DeepSeek，OpenAI 兼容协议）：课表转换与 agent 共用 */
@Service
public class LlmClient {

    private static final Logger log = LoggerFactory.getLogger(LlmClient.class);

    private final RestClient client;
    private final AgentBudgetService budgetService;

    @Autowired
    public LlmClient(AgentBudgetService budgetService) {
        this(budgetService, RestClient.builder().build());
    }

    /** 测试用：注入 RestClient；生产走上面的构造器。 */
    LlmClient(AgentBudgetService budgetService, RestClient client) {
        this.budgetService = budgetService;
        this.client = client;
    }

    @Value("${llm.api.url}")
    private String llmUrl;

    @Value("${llm.model}")
    private String llmModel;

    /**
     * 课表文件转换单独使用的模型。deepseek-flash 带 reasoning，长课表可能把
     * max_tokens 耗尽；导入走 deepseek-chat，agent 仍保持原模型。
     */
    @Value("${llm.timetable.model:deepseek-chat}")
    private String timetableModel;

    @Value("${llm.api.key:}")
    private String llmKey;

    /** 输出上限：防止结构化 JSON 被截断；默认 1500，可在 application.properties 覆盖 */
    @Value("${llm.max-tokens:1500}")
    private int maxTokens = 1500;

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

    /** 课表文件转换专用入口：独立配置模型，默认 deepseek-chat。 */
    public String chatForTimetable(String systemPrompt, String userContent) {
        return doChat(systemPrompt, userContent, false, timetableModelName());
    }

    private String timetableModelName() {
        return timetableModel == null || timetableModel.isBlank() ? llmModel : timetableModel;
    }

    private String doChat(String systemPrompt, String userContent, boolean jsonMode) {
        return doChat(systemPrompt, userContent, jsonMode, llmModel);
    }

    private String doChat(String systemPrompt, String userContent, boolean jsonMode, String model) {
        if (llmKey == null || llmKey.isBlank()) {
            throw new IllegalStateException("未配置 LLM_API_KEY 环境变量");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model == null || model.isBlank() ? llmModel : model);
        body.put("temperature", 0.2);
        body.put("max_tokens", maxTokens > 0 ? maxTokens : 1500);
        body.put("messages", List.of(
            Map.of("role", "system", "content", systemPrompt),
            Map.of("role", "user", "content", userContent)));
        if (jsonMode) {
            // 注意：DeepSeek 要求 prompt 中出现 "json" 字样（我们的提示词都包含）
            body.put("response_format", Map.of("type", "json_object"));
        }

        long reserved = 0;
        boolean reservedTokens = false;
        try {
            // 每次真实 LLM 调用前预扣（含 prompt/输出余量），防止 loop/并发穿透预算。
            long promptChars = (long) (systemPrompt == null ? 0 : systemPrompt.length())
                + (userContent == null ? 0 : userContent.length());
            reserved = budgetService.reserveGlobalTokens(promptChars,
                maxTokens > 0 ? maxTokens : 1500);
            reservedTokens = true;

            LlmCallRecorder.recordCall();
            Map<String, Object> resp = client.post()
                .uri(llmUrl)
                .header("Authorization", "Bearer " + llmKey)
                .header("Content-Type", "application/json")
                .body(body)
                .retrieve()
                .body(Map.class);
            long actualTotal = recordUsage(resp);
            budgetService.settleGlobalTokens(reserved, actualTotal);
            reservedTokens = false;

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
        } finally {
            if (reservedTokens) {
                // 上游失败/空响应/结算异常时，尽量退回预扣，避免预算被永久占用。
                try {
                    budgetService.settleGlobalTokens(reserved, 0);
                } catch (Exception e) {
                    log.warn("退回 Token 预扣失败，预扣 {} tokens 可能暂时占用预算", reserved, e);
                }
            }
        }
    }

    /** 解析响应里的 usage；缺字段 / null 响应均按 0 记，不影响主流程 */
    private static long recordUsage(Map<String, Object> resp) {
        long prompt = 0;
        long completion = 0;
        long total = 0;
        if (resp != null) {
            Object usageObj = resp.get("usage");
            if (usageObj instanceof Map<?, ?> usage) {
                prompt = asLong(usage.get("prompt_tokens"));
                completion = asLong(usage.get("completion_tokens"));
                total = asLong(usage.get("total_tokens"));
            }
        }
        if (total == 0) {
            total = prompt + completion;
        }
        LlmCallRecorder.recordUsage(prompt, completion, total);
        return total;
    }

    private static long asLong(Object o) {
        return o instanceof Number n ? n.longValue() : 0L;
    }
}
