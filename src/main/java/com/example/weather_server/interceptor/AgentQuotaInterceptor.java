package com.example.weather_server.interceptor;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import com.example.weather_server.service.AgentBudgetService;
import com.example.weather_server.service.AgentBudgetUnavailableException;

/** /agent/chat 的单用户每日次数限制；排在鉴权之后。Redis 故障时 fail-closed。 */
@Component
public class AgentQuotaInterceptor implements HandlerInterceptor {

    private final AgentBudgetService budgetService;

    public AgentQuotaInterceptor(AgentBudgetService budgetService) {
        this.budgetService = budgetService;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws Exception {
        Object subject = request.getAttribute("authUsername");
        String identity = subject instanceof String s && !s.isBlank()
            ? s : request.getRemoteAddr();

        try {
            if (!budgetService.acquireUserRequest(identity)) {
                response.setStatus(429);
                response.setContentType("application/json;charset=UTF-8");
                response.getWriter().write(
                    "{\"code\":4006,\"message\":\"你今天的 AI 助手使用次数已达上限，明天 0 点自动恢复\"}");
                return false;
            }
        } catch (AgentBudgetUnavailableException e) {
            response.setStatus(503);
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write(
                "{\"code\":4007,\"message\":\"成本保护服务暂不可用，请稍后再试\"}");
            return false;
        }
        return true;
    }
}
