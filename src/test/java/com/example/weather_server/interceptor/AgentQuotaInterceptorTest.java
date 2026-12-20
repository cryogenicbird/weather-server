package com.example.weather_server.interceptor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import com.example.weather_server.service.AgentBudgetService;
import com.example.weather_server.service.AgentBudgetUnavailableException;

class AgentQuotaInterceptorTest {

    private AgentBudgetService budgetService;
    private AgentQuotaInterceptor interceptor;
    private MockHttpServletRequest request;
    private MockHttpServletResponse response;

    @BeforeEach
    void setUp() {
        budgetService = mock(AgentBudgetService.class);
        interceptor = new AgentQuotaInterceptor(budgetService);
        request = new MockHttpServletRequest();
        request.setAttribute("authUsername", "alice");
        response = new MockHttpServletResponse();
    }

    @Test
    void allowsWithinDailyLimit() throws Exception {
        when(budgetService.acquireUserRequest("alice")).thenReturn(true);
        assertTrue(interceptor.preHandle(request, response, new Object()));
        assertEquals(200, response.getStatus());
    }

    @Test
    void deniesUserDailyLimitWith4006() throws Exception {
        when(budgetService.acquireUserRequest("alice")).thenReturn(false);
        assertFalse(interceptor.preHandle(request, response, new Object()));
        assertEquals(429, response.getStatus());
        assertTrue(response.getContentAsString().contains("\"code\":4006"));
    }

    @Test
    void redisFailureIsFailClosedWith503() throws Exception {
        when(budgetService.acquireUserRequest("alice"))
            .thenThrow(new AgentBudgetUnavailableException("down"));
        assertFalse(interceptor.preHandle(request, response, new Object()));
        assertEquals(503, response.getStatus());
        assertTrue(response.getContentAsString().contains("\"code\":4007"));
    }
}
