package com.example.weather_server.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import com.example.weather_server.UserJwt;
import com.example.weather_server.UserMapper;
import com.example.weather_server.service.AgentBudgetService;
import com.example.weather_server.service.TimetableAgentService;
import com.example.weather_server.service.WeatherService;

/** 验证 /agent/chat 的日配额拦截器确实在 Controller/LLM 之前生效。 */
@SpringBootTest
class AgentCostGuardControllerTest {

    private MockMvc mockMvc;

    @Autowired
    private WebApplicationContext context;

    @MockitoBean
    private UserMapper userMapper;

    @MockitoBean
    private WeatherService weatherService;

    @MockitoBean
    private StringRedisTemplate redis;

    @MockitoBean
    private ValueOperations<String, String> valueOps;

    @MockitoBean
    private AgentBudgetService budgetService;

    @MockitoBean
    private TimetableAgentService agentService;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
        when(redis.opsForValue()).thenReturn(valueOps);
        when(valueOps.increment(anyString())).thenReturn(1L);
    }

    @Test
    void userQuotaExceededReturns4006WithoutCallingAgent() throws Exception {
        String token = UserJwt.sign("alice");
        when(budgetService.acquireUserRequest("alice")).thenReturn(false);

        mockMvc.perform(post("/agent/chat")
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"timetableText\":\"\",\"currentWeek\":10,"
                    + "\"messages\":[{\"role\":\"user\",\"content\":\"你好\"}],\"memory\":[]}"))
            .andExpect(status().isTooManyRequests())
            .andExpect(jsonPath("$.code").value(4006));

        verify(agentService, never()).chat(any(), any(), any(), any());
    }

    @Test
    void withinQuotaCallsAgent() throws Exception {
        String token = UserJwt.sign("alice");
        when(budgetService.acquireUserRequest("alice")).thenReturn(true);
        Map<String, Object> reply = new LinkedHashMap<>();
        reply.put("code", 0);
        reply.put("reply", "ok");
        reply.put("actions", List.of());
        reply.put("changed", false);
        when(agentService.chat(any(), any(), any(), any())).thenReturn(reply);

        mockMvc.perform(post("/agent/chat")
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"timetableText\":\"\",\"currentWeek\":10,"
                    + "\"messages\":[{\"role\":\"user\",\"content\":\"你好\"}],\"memory\":[]}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0));

        verify(agentService).chat(any(), any(), any(), any());
    }
}
