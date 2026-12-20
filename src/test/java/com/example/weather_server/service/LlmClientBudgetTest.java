package com.example.weather_server.service;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.RestClient;

class LlmClientBudgetTest {

    private AgentBudgetService budgetService;
    private LlmClient client;

    @BeforeEach
    void setUp() {
        budgetService = mock(AgentBudgetService.class);
        client = new LlmClient(budgetService);
        ReflectionTestUtils.setField(client, "llmUrl", "http://127.0.0.1:1/chat/completions");
        ReflectionTestUtils.setField(client, "llmModel", "test-model");
        ReflectionTestUtils.setField(client, "llmKey", "test-key");
        ReflectionTestUtils.setField(client, "maxTokens", 1500);
    }

    @Test
    void normalCallSettlesActualUsage() {
        when(budgetService.reserveGlobalTokens(anyLong(), anyInt())).thenReturn(6000L);
        RestClient rest = mock(RestClient.class);
        RestClient.RequestBodyUriSpec uriSpec = mock(RestClient.RequestBodyUriSpec.class);
        RestClient.RequestBodySpec bodySpec = mock(RestClient.RequestBodySpec.class);
        RestClient.ResponseSpec responseSpec = mock(RestClient.ResponseSpec.class);
        Map<String, Object> resp = Map.of(
            "choices", List.of(Map.of("message", Map.of("content", "ok"))),
            "usage", Map.of("prompt_tokens", 10, "completion_tokens", 20, "total_tokens", 30));
        when(rest.post()).thenReturn(uriSpec);
        when(uriSpec.uri(anyString())).thenReturn(bodySpec);
        when(bodySpec.header(anyString(), any(String[].class))).thenReturn(bodySpec);
        when(bodySpec.body(any(Map.class))).thenReturn(bodySpec);
        when(bodySpec.retrieve()).thenReturn(responseSpec);
        when(responseSpec.body(Map.class)).thenReturn(resp);
        LlmClient normal = new LlmClient(budgetService, rest);
        ReflectionTestUtils.setField(normal, "llmUrl", "http://127.0.0.1:1/chat/completions");
        ReflectionTestUtils.setField(normal, "llmModel", "test-model");
        ReflectionTestUtils.setField(normal, "llmKey", "test-key");
        ReflectionTestUtils.setField(normal, "maxTokens", 1500);

        assertEquals("ok", normal.chat("system", "user"));
        verify(budgetService).settleGlobalTokens(6000L, 30L);
    }

    @Test
    void globalBudgetExceededStopsBeforeHttpCall() {
        when(budgetService.reserveGlobalTokens(anyLong(), anyInt()))
            .thenThrow(new AgentBudgetExceededException("今日 AI 助手公共额度已用完，明天 0 点自动恢复"));

        assertThrows(AgentBudgetExceededException.class,
            () -> client.chatJson("system json", "user"));
        verify(budgetService).reserveGlobalTokens(anyLong(), anyInt());
    }

    @Test
    void redisBudgetFailureIsFailClosedBeforeHttpCall() {
        when(budgetService.reserveGlobalTokens(anyLong(), anyInt()))
            .thenThrow(new AgentBudgetUnavailableException("redis down"));

        assertThrows(AgentBudgetUnavailableException.class,
            () -> client.chatJson("system json", "user"));
    }
}
