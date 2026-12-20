package com.example.weather_server.service.timetable;

import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import com.example.weather_server.service.AgentBudgetService;

/**
 * OpenAI 兼容的 VLM endpoint（可配置，不绑定模型）。
 * 未配置 VLM_API_URL / VLM_API_KEY / VLM_MODEL 时 isConfigured()=false，不影响应用启动。
 * 每次调用前通过 AgentBudgetService 预扣全局 Token 预算，调用后按 usage 结算。
 */
@Component
public class OpenAiCompatibleVisionClient implements VisionClient {

    private static final Logger log = LoggerFactory.getLogger(OpenAiCompatibleVisionClient.class);

    private final RestClient client;
    private final AgentBudgetService budgetService;

    @Autowired
    public OpenAiCompatibleVisionClient(AgentBudgetService budgetService) {
        this(budgetService, RestClient.builder().build());
    }

    /** 测试用：注入 RestClient。 */
    OpenAiCompatibleVisionClient(AgentBudgetService budgetService, RestClient client) {
        this.budgetService = budgetService;
        this.client = client;
    }

    @Value("${vlm.api.url:}")
    private String vlmUrl = "";

    @Value("${vlm.api.key:}")
    private String vlmKey = "";

    @Value("${vlm.model:}")
    private String vlmModel = "";

    @Value("${vlm.max-tokens:1200}")
    private int vlmMaxTokens = 1200;

    @Override
    public boolean isConfigured() {
        return vlmUrl != null && !vlmUrl.isBlank()
            && vlmKey != null && !vlmKey.isBlank()
            && vlmModel != null && !vlmModel.isBlank();
    }

    @Override
    public VisionRecognition recognize(String prompt, byte[] imageBytes, String mimeType) {
        if (!isConfigured()) {
            throw new VisionUnavailableException("图片识别服务未配置（需要 VLM_API_URL / VLM_API_KEY / VLM_MODEL）");
        }
        if (imageBytes == null || imageBytes.length == 0) {
            throw new VisionProcessingException("图片内容为空");
        }
        String safePrompt = prompt == null ? "" : prompt;
        int maxOut = vlmMaxTokens > 0 ? vlmMaxTokens : 1200;
        String dataUrl = "data:" + mimeType + ";base64,"
            + Base64.getEncoder().encodeToString(imageBytes);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", vlmModel);
        body.put("temperature", 0.1);
        body.put("max_tokens", maxOut);
        body.put("messages", List.of(Map.of(
            "role", "user",
            "content", List.of(
                Map.of("type", "text", "text", safePrompt),
                Map.of("type", "image_url", "image_url", Map.of("url", dataUrl))
            ))));

        long reserved = 0;
        boolean reservedTokens = false;
        try {
            // 图片没有精确 token 计数；用 prompt 字符数 + 图片字节/4 作为保守预扣量级
            long promptChars = (long) safePrompt.length() + imageBytes.length / 4L;
            reserved = budgetService.reserveGlobalTokens(promptChars, maxOut);
            reservedTokens = true;

            Map<String, Object> resp = client.post()
                .uri(vlmUrl)
                .header("Authorization", "Bearer " + vlmKey)
                .header("Content-Type", "application/json")
                .body(body)
                .retrieve()
                .body(Map.class);

            long promptTokens = 0;
            long completionTokens = 0;
            long totalTokens = 0;
            if (resp != null && resp.get("usage") instanceof Map<?, ?> usage) {
                promptTokens = asLong(usage.get("prompt_tokens"));
                completionTokens = asLong(usage.get("completion_tokens"));
                totalTokens = asLong(usage.get("total_tokens"));
                if (totalTokens == 0) {
                    totalTokens = promptTokens + completionTokens;
                }
            }
            budgetService.settleGlobalTokens(reserved, totalTokens);
            reservedTokens = false;

            if (resp == null) {
                throw new VisionProcessingException("VLM 返回了空响应");
            }
            Object choicesObj = resp.get("choices");
            if (!(choicesObj instanceof List<?> choices) || choices.isEmpty()
                || !(choices.get(0) instanceof Map<?, ?> choice)
                || !(choice.get("message") instanceof Map<?, ?> message)
                || !(message.get("content") instanceof String content)) {
                throw new VisionProcessingException("VLM 响应结构不合法");
            }
            if (content.isBlank()) {
                throw new VisionProcessingException("VLM 返回了空内容");
            }
            return new VisionRecognition(content.trim(), promptTokens, completionTokens, totalTokens);
        } catch (RestClientException e) {
            throw new VisionProcessingException("VLM 服务调用失败", e);
        } finally {
            if (reservedTokens) {
                try {
                    budgetService.settleGlobalTokens(reserved, 0);
                } catch (Exception e) {
                    log.warn("退回 VLM Token 预扣失败，预扣 {} tokens 可能暂时占用预算", reserved, e);
                }
            }
        }
    }

    private static long asLong(Object o) {
        return o instanceof Number n ? n.longValue() : 0L;
    }
}
