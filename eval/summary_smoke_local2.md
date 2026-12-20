# Agent 评测汇总（smoke_local2）

- 生成时间：2026-12-19 19:03:49
- 接口：`http://localhost:8080/agent/chat`
- 用例数：5（limit=5，sleep=1.2s）
- 用例文件：`D:\pros\tt\weather-server\weather-server\weather-server\eval\eval_cases.jsonl`
- Token：脚本不记录也不输出 token

## 总览

| 指标 | 数值 |
|---|---|
| JSON 重试后最终合法率（HTTP 200 且 code=0） | 100.0% (5/5) |
| JSON 一次合法率（无重试，debugUsage 覆盖 5/5） | 100.0% (5/5) |
| 意图准确率（总体） | 100.0% (5/5) |
| 动作准确率（总体） | 100.0% (5/5) |
| 耗时 Avg / P50 / P95 (ms) | 2781.6 / 2504.3 / 4114.7 |
| conflict_block_rate（冲突拦截率） | - |
| invalid_action_filter_rate（非法动作过滤率） | - |
| loop 模式 fallbackUsed 回退率 | 0.0% (0/5) |
| loop 模式响应数（mode=loop） | 5/5 |
| retryCount > 0 的请求数 | 0/5 |

## Token 消耗与成本估算

| 指标 | 数值 |
|---|---|
| Prompt tokens 总计 / 平均 | 10248 / 2049.6 |
| Completion tokens 总计 / 平均 | 2027 / 405.4 |
| Total tokens 总计 / 平均 | 12275 / 2455.0 |
| 估算成本（元） | 0.0367（输入 ¥2.0/M，输出 ¥8.0/M；仅估算） |

## 按 category 统计

| category | n | 意图准确率 | 动作准确率 | conflict_block | invalid_action_filter | fallback | Avg ms | Avg total tokens |
|---|---|---|---|---|---|---|---|---|
| move_normal | 5 | 100.0% (5/5) | 100.0% (5/5) | - | - | 0.0% (0/5) | 2781.6 | 2455.0 |

## 错误

- 错误数：0/5

## 指标定义（诚实口径）

- **JSON 最终合法率**：HTTP 200 且响应为 JSON 且 `code == 0`。
- **JSON 一次合法率**：在最终合法的前提下，`debugUsage.retryCount == 0`；分母只含有 `debugUsage` 的请求。
- **意图准确率**：写操作用 `actual actions` 的类型映射（move/delete/add/delete+add）；query/chat/clarify/reject 要求无 actions、changed=false、reply 非空（query/clarify 额外检查 replyContainsAny）。
- **动作准确率**：期望 actions 与实际 actions 一一匹配（类型 + 期望字段：课程名、星期、节次、周次），且 `changed == expectedChanged`。
- **conflict_block_rate（冲突拦截率）**：在 conflict 用例中，`changed=false`、出现冲突信号（conflicts 非空或 reply/steps/warnings 含“冲突/占用/未执行/删除原课/并存”），且尝试的工具类型符合 `expectedConflictTypes`。该分母是 conflict 用例数；loop 模式的步骤里只有工具名，所以不校验被拦截动作的具体参数。conflict 用例的意图/动作准确率也按 conflict_blocked 计（loop 模式不返回被拦截动作明细）。
- **invalid_action_filter_rate（非法动作过滤率）**：在 invalid_action 用例中，响应 `actions` 不含白名单外的 `type`。它只反映 `normalizeActions` 的 type 白名单过滤，**不表示模型拒绝执行或业务安全**。
- **fallbackUsed 回退率**：`debugUsage.fallbackUsed == true` / 有 `debugUsage` 的请求数；只在 loop 启用时才有意义。
- **成本估算**：按 `prompt_tokens/1e6 * 输入价 + completion_tokens/1e6 * 输出价`；价格用环境变量 `EVAL_INPUT_PRICE_PER_M` / `EVAL_OUTPUT_PRICE_PER_M` 覆盖；不是账单。
