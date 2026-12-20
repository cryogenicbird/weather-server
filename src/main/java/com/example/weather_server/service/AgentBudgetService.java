package com.example.weather_server.service;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

/**
 * AI 成本保护：Redis 计数 + Lua 原子操作。
 *
 * 用户每日次数：/agent/chat 每请求一次；全局 Token 预算：每次真实 LLM 调用前预扣、
 * 调用后用 usage 结算。Redis 不可用时对付费 LLM 采用 fail-closed。
 */
@Service
public class AgentBudgetService {

    private static final Logger log = LoggerFactory.getLogger(AgentBudgetService.class);

    private static final long TTL_SECONDS = 48L * 3600L;
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ISO_LOCAL_DATE;

    /** 用户日限额：当前值 < limit 才 INCR，原子地返回是否放行。 */
    private static final DefaultRedisScript<Long> USER_QUOTA_SCRIPT = new DefaultRedisScript<>("""
        local current = tonumber(redis.call('GET', KEYS[1]) or '0')
        local limit = tonumber(ARGV[1])
        if current >= limit then
            return 0
        end
        local next = redis.call('INCR', KEYS[1])
        if next == 1 then
            redis.call('EXPIRE', KEYS[1], ARGV[2])
        end
        return 1
        """, Long.class);

    /** 全局 Token 预算：剩余够（或超过）才预扣；不足返回 -1。 */
    private static final DefaultRedisScript<Long> RESERVE_TOKENS_SCRIPT = new DefaultRedisScript<>("""
        local used = tonumber(redis.call('GET', KEYS[1]) or '0')
        local limit = tonumber(ARGV[1])
        local reserve = tonumber(ARGV[2])
        if used + reserve > limit then
            return -1
        end
        redis.call('INCRBY', KEYS[1], reserve)
        redis.call('EXPIRE', KEYS[1], ARGV[3])
        return reserve
        """, Long.class);

    /** 调用完成后按真实 usage 结算：补扣或退回预扣差额，并刷新 48h TTL。 */
    private static final DefaultRedisScript<Long> SETTLE_TOKENS_SCRIPT = new DefaultRedisScript<>("""
        local used = tonumber(redis.call('GET', KEYS[1]) or '0')
        local reserved = tonumber(ARGV[1])
        local actual = tonumber(ARGV[2])
        local next = used + actual - reserved
        if next < 0 then
            next = 0
        end
        redis.call('SET', KEYS[1], next, 'EX', ARGV[3])
        return next
        """, Long.class);

    private final StringRedisTemplate redis;

    @Value("${agent.quota.user-daily-limit:20}")
    private long userDailyLimit = 20;

    @Value("${agent.budget.global-daily-tokens:200000}")
    private long globalDailyTokens = 200000;

    /**
     * 单次调用预扣下限（含 prompt + completion 余量）。每次 LLM 调用都会预扣，
     * 调用后按真实 usage 退回/补扣，避免并发请求同时穿透预算。
     */
    @Value("${agent.budget.per-call-reserve-tokens:6000}")
    private long perCallReserveTokens = 6000;

    public AgentBudgetService(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /** 领取一次用户日配额；超限返回 false。 */
    public boolean acquireUserRequest(String subject) {
        String key = "agent:quota:user:" + (subject == null || subject.isBlank() ? "unknown" : subject)
            + ":" + today();
        try {
            Long result = redis.execute(USER_QUOTA_SCRIPT, List.of(key),
                String.valueOf(userDailyLimit), String.valueOf(TTL_SECONDS));
            if (result == null) {
                throw new AgentBudgetUnavailableException("成本保护计数异常，请稍后再试");
            }
            return result == 1L;
        } catch (DataAccessException e) {
            throw new AgentBudgetUnavailableException("成本保护服务暂不可用，请稍后再试", e);
        }
    }

    /**
     * 调用 LLM 前预扣全局 Token 预算。按 prompt 字符数和输出上限保守预扣，
     * 至少预扣 per-call-reserve-tokens；余额不足抛 4005。
     */
    public long reserveGlobalTokens(long promptChars, int maxCompletionTokens) {
        long reserve = Math.max(perCallReserveTokens,
            Math.max(0, promptChars) + Math.max(0, maxCompletionTokens));
        String key = globalKey();
        try {
            Long result = redis.execute(RESERVE_TOKENS_SCRIPT, List.of(key),
                String.valueOf(globalDailyTokens), String.valueOf(reserve), String.valueOf(TTL_SECONDS));
            if (result == null) {
                throw new AgentBudgetUnavailableException("成本保护计数异常，请稍后再试");
            }
            if (result < 0) {
                throw new AgentBudgetExceededException("今日 AI 助手公共额度已用完，明天 0 点自动恢复");
            }
            return result;
        } catch (DataAccessException e) {
            throw new AgentBudgetUnavailableException("成本保护服务暂不可用，请稍后再试", e);
        }
    }

    /** 调用 LLM 后结算真实 usage；actual 大于预扣时会补扣（可能略超上限，属于单次不可预知的尾差）。 */
    public void settleGlobalTokens(long reservedTokens, long actualTotalTokens) {
        try {
            Long result = redis.execute(SETTLE_TOKENS_SCRIPT, List.of(globalKey()),
                String.valueOf(reservedTokens), String.valueOf(Math.max(0, actualTotalTokens)),
                String.valueOf(TTL_SECONDS));
            if (result == null) {
                log.warn("Token 预算结算返回空值，可能影响后续预算精度");
            }
        } catch (DataAccessException e) {
            throw new AgentBudgetUnavailableException("成本保护结算失败，请稍后再试", e);
        }
    }

    private static String today() {
        return LocalDate.now(ZONE).format(DAY);
    }

    private static String globalKey() {
        return "agent:budget:tokens:" + today();
    }
}
