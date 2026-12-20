package com.example.weather_server.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class AgentBudgetServiceTest {

    @Mock
    private StringRedisTemplate redis;

    @InjectMocks
    private AgentBudgetService service;

    @BeforeEach
    void defaults() {
        ReflectionTestUtils.setField(service, "userDailyLimit", 20L);
        ReflectionTestUtils.setField(service, "globalDailyTokens", 200000L);
        ReflectionTestUtils.setField(service, "perCallReserveTokens", 6000L);
    }

    @Test
    void userQuotaAllowsUntilLimit() {
        when(redis.execute(any(RedisScript.class), anyList(), any(Object[].class))).thenReturn(1L);
        assertTrue(service.acquireUserRequest("alice"));

        when(redis.execute(any(RedisScript.class), anyList(), any(Object[].class))).thenReturn(0L);
        assertFalse(service.acquireUserRequest("alice"));
        verify(redis, org.mockito.Mockito.atLeast(2)).execute(any(RedisScript.class), anyList(), any(Object[].class));
    }

    @Test
    void globalReserveAllowsAndSettles() {
        when(redis.execute(any(RedisScript.class), anyList(), any(Object[].class))).thenReturn(6000L);
        long reserved = service.reserveGlobalTokens(100, 1500);
        assertEquals(6000L, reserved);

        when(redis.execute(any(RedisScript.class), anyList(), any(Object[].class))).thenReturn(1000L);
        service.settleGlobalTokens(reserved, 1234L);
        verify(redis, org.mockito.Mockito.atLeast(2)).execute(any(RedisScript.class), anyList(), any(Object[].class));
    }

    @Test
    void globalReserveExceededThrows4005Exception() {
        when(redis.execute(any(RedisScript.class), anyList(), any(Object[].class))).thenReturn(-1L);
        assertThrows(AgentBudgetExceededException.class,
            () -> service.reserveGlobalTokens(100, 1500));
    }

    @Test
    void redisFailureIsFailClosed() {
        when(redis.execute(any(RedisScript.class), anyList(), any(Object[].class)))
            .thenThrow(new RedisConnectionFailureException("redis down"));
        assertThrows(AgentBudgetUnavailableException.class,
            () -> service.acquireUserRequest("alice"));
        assertThrows(AgentBudgetUnavailableException.class,
            () -> service.reserveGlobalTokens(100, 1500));
    }
}
