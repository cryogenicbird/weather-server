package com.example.weather_server.service;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 单请求线程的 LLM 调用侧信道记录器。
 * 不改变 LlmClient 的对外签名；AgentController 在请求前后 start / snapshot / clear。
 */
public final class LlmCallRecorder {

    private LlmCallRecorder() {}

    private static final class Stats {
        long promptTokens;
        long completionTokens;
        long totalTokens;
        int llmCalls;
        int retryCount;
        boolean fallbackUsed;

        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("promptTokens", promptTokens);
            m.put("completionTokens", completionTokens);
            m.put("totalTokens", totalTokens);
            m.put("llmCalls", llmCalls);
            m.put("retryCount", retryCount);
            m.put("fallbackUsed", fallbackUsed);
            return m;
        }
    }

    private static final ThreadLocal<Stats> CURRENT = new ThreadLocal<>();

    public static void start() {
        CURRENT.set(new Stats());
    }

    public static void recordCall() {
        Stats s = CURRENT.get();
        if (s != null) {
            s.llmCalls++;
        }
    }

    public static void recordUsage(long promptTokens, long completionTokens, long totalTokens) {
        Stats s = CURRENT.get();
        if (s == null) {
            return;
        }
        s.promptTokens += Math.max(0, promptTokens);
        s.completionTokens += Math.max(0, completionTokens);
        s.totalTokens += Math.max(0, totalTokens);
    }

    public static void recordRetry() {
        Stats s = CURRENT.get();
        if (s != null) {
            s.retryCount++;
        }
    }

    public static void markFallback() {
        Stats s = CURRENT.get();
        if (s != null) {
            s.fallbackUsed = true;
        }
    }

    public static Map<String, Object> snapshot() {
        Stats s = CURRENT.get();
        return (s == null ? new Stats() : s).toMap();
    }

    public static void clear() {
        CURRENT.remove();
    }
}
