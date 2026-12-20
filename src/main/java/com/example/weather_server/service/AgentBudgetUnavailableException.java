package com.example.weather_server.service;

/** 成本保护依赖的 Redis 不可用：付费 LLM 接口采用 fail-closed（HTTP 503, code=4007）。 */
public class AgentBudgetUnavailableException extends RuntimeException {
    public AgentBudgetUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }

    public AgentBudgetUnavailableException(String message) {
        super(message);
    }
}
