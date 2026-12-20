package com.example.weather_server.service;

/** 全局每日 Token 预算已用完（HTTP 429, code=4005）。 */
public class AgentBudgetExceededException extends RuntimeException {
    public AgentBudgetExceededException(String message) {
        super(message);
    }
}
