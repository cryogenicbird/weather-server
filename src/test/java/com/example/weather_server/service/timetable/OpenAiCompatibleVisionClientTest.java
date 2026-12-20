package com.example.weather_server.service.timetable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import com.example.weather_server.service.AgentBudgetExceededException;
import com.example.weather_server.service.AgentBudgetService;
import com.example.weather_server.service.AgentBudgetUnavailableException;

class OpenAiCompatibleVisionClientTest {

    private AgentBudgetService budgetService;

    @BeforeEach
    void setUp() {
        budgetService = mock(AgentBudgetService.class);
    }

    private static OpenAiCompatibleVisionClient configured(AgentBudgetService budget, RestClient rest) {
        OpenAiCompatibleVisionClient client = new OpenAiCompatibleVisionClient(budget, rest);
        ReflectionTestUtils.setField(client, "vlmUrl", "http://127.0.0.1:1/chat/completions");
        ReflectionTestUtils.setField(client, "vlmKey", "test-key");
        ReflectionTestUtils.setField(client, "vlmModel", "test-vlm");
        ReflectionTestUtils.setField(client, "vlmMaxTokens", 1200);
        return client;
    }

    private static RestClient mockChain(Map<String, Object> resp) {
        RestClient rest = mock(RestClient.class);
        RestClient.RequestBodyUriSpec uriSpec = mock(RestClient.RequestBodyUriSpec.class);
        RestClient.RequestBodySpec bodySpec = mock(RestClient.RequestBodySpec.class);
        RestClient.ResponseSpec responseSpec = mock(RestClient.ResponseSpec.class);
        when(rest.post()).thenReturn(uriSpec);
        when(uriSpec.uri(anyString())).thenReturn(bodySpec);
        when(bodySpec.header(anyString(), any(String[].class))).thenReturn(bodySpec);
        when(bodySpec.body(any(Map.class))).thenReturn(bodySpec);
        when(bodySpec.retrieve()).thenReturn(responseSpec);
        when(responseSpec.body(Map.class)).thenReturn(resp);
        return rest;
    }

    @Test
    void disabledWhenAnyConfigMissing() {
        OpenAiCompatibleVisionClient client = new OpenAiCompatibleVisionClient(budgetService, mock(RestClient.class));
        assertFalse(client.isConfigured());
        assertThrows(VisionUnavailableException.class,
            () -> client.recognize("prompt", new byte[]{1, 2, 3}, "image/png"));
        verifyNoInteractions(budgetService);
    }

    @Test
    void successReservesAndSettlesActualUsage() {
        when(budgetService.reserveGlobalTokens(anyLong(), anyInt())).thenReturn(6000L);
        Map<String, Object> resp = Map.of(
            "choices", List.of(Map.of("message", Map.of("content",
                "{\"text\":\"周一 高等数学 李明 1-2节 A101 1-8周\",\"warnings\":[]}"))),
            "usage", Map.of("prompt_tokens", 100, "completion_tokens", 20, "total_tokens", 120));
        RestClient rest = mockChain(resp);
        OpenAiCompatibleVisionClient client = configured(budgetService, rest);

        VisionRecognition r = client.recognize("识别这张课表", new byte[]{1, 2, 3}, "image/png");

        assertTrue(r.content().contains("高等数学"));
        assertEquals(120L, r.totalTokens());
        verify(budgetService).reserveGlobalTokens(anyLong(), anyInt());
        verify(budgetService).settleGlobalTokens(6000L, 120L);
    }

    @Test
    void missingUsageSettlesZero() {
        when(budgetService.reserveGlobalTokens(anyLong(), anyInt())).thenReturn(6000L);
        Map<String, Object> resp = Map.of(
            "choices", List.of(Map.of("message", Map.of("content", "ok"))));
        RestClient rest = mockChain(resp);
        OpenAiCompatibleVisionClient client = configured(budgetService, rest);

        VisionRecognition r = client.recognize("prompt", new byte[]{1}, "image/png");

        assertEquals(0L, r.totalTokens());
        verify(budgetService).settleGlobalTokens(6000L, 0L);
    }

    @Test
    void budgetExceededStopsBeforeHttpCall() {
        when(budgetService.reserveGlobalTokens(anyLong(), anyInt()))
            .thenThrow(new AgentBudgetExceededException("今日 AI 助手公共额度已用完"));
        RestClient rest = mock(RestClient.class);
        OpenAiCompatibleVisionClient client = configured(budgetService, rest);

        assertThrows(AgentBudgetExceededException.class,
            () -> client.recognize("prompt", new byte[]{1}, "image/png"));
        verify(rest, never()).post();
    }

    @Test
    void budgetUnavailableIsFailClosed() {
        when(budgetService.reserveGlobalTokens(anyLong(), anyInt()))
            .thenThrow(new AgentBudgetUnavailableException("redis down"));
        RestClient rest = mock(RestClient.class);
        OpenAiCompatibleVisionClient client = configured(budgetService, rest);

        assertThrows(AgentBudgetUnavailableException.class,
            () -> client.recognize("prompt", new byte[]{1}, "image/png"));
        verify(rest, never()).post();
    }

    @Test
    void httpFailureRefundsReserveAndReportsVisionError() {
        when(budgetService.reserveGlobalTokens(anyLong(), anyInt())).thenReturn(6000L);
        RestClient rest = mock(RestClient.class);
        when(rest.post()).thenThrow(new ResourceAccessException("down"));
        OpenAiCompatibleVisionClient client = configured(budgetService, rest);

        assertThrows(VisionProcessingException.class,
            () -> client.recognize("prompt", new byte[]{1}, "image/png"));
        verify(budgetService).settleGlobalTokens(6000L, 0L);
    }
}
