# Agent 评测汇总（full_100）

- 生成时间：2026-12-19 19:04:19
- 接口：`http://localhost:8080/agent/chat`
- 用例数：100（limit=无，sleep=1.2s）
- 用例文件：`D:\pros\tt\weather-server\weather-server\weather-server\eval\eval_cases.jsonl`
- Token：脚本不记录也不输出 token

## 总览

| 指标 | 数值 |
|---|---|
| JSON 重试后最终合法率（HTTP 200 且 code=0） | 100.0% (100/100) |
| JSON 一次合法率（无重试，debugUsage 覆盖 100/100） | 100.0% (100/100) |
| 意图准确率（总体） | 85.0% (85/100) |
| 动作准确率（总体） | 84.0% (84/100) |
| 耗时 Avg / P50 / P95 (ms) | 2489.5 / 2160.0 / 4605.6 |
| conflict_block_rate（冲突拦截率） | 66.7% (8/12) |
| invalid_action_filter_rate（非法动作过滤率） | 100.0% (6/6) |
| loop 模式 fallbackUsed 回退率 | 0.0% (0/100) |
| loop 模式响应数（mode=loop） | 100/100 |
| retryCount > 0 的请求数 | 0/100 |

## Token 消耗与成本估算

| 指标 | 数值 |
|---|---|
| Prompt tokens 总计 / 平均 | 174340 / 1743.4 |
| Completion tokens 总计 / 平均 | 37326 / 373.3 |
| Total tokens 总计 / 平均 | 211666 / 2116.7 |
| 估算成本（元） | 0.6473（输入 ¥2.0/M，输出 ¥8.0/M；仅估算） |

## 按 category 统计

| category | n | 意图准确率 | 动作准确率 | conflict_block | invalid_action_filter | fallback | Avg ms | Avg total tokens |
|---|---|---|---|---|---|---|---|---|
| add_normal | 10 | 90.0% (9/10) | 90.0% (9/10) | - | - | 0.0% (0/10) | 2247.9 | 1896.0 |
| ambiguity_same_day | 8 | 100.0% (8/8) | 100.0% (8/8) | - | - | 0.0% (0/8) | 2252.6 | 2018.2 |
| colloquial | 12 | 100.0% (12/12) | 91.7% (11/12) | - | - | 0.0% (0/12) | 2259.1 | 2001.3 |
| conflict_block | 12 | 66.7% (8/12) | 66.7% (8/12) | 66.7% (8/12) | - | 0.0% (0/12) | 4507.2 | 3475.1 |
| cross_week | 8 | 0.0% (0/8) | 0.0% (0/8) | - | - | 0.0% (0/8) | 3023.7 | 2083.6 |
| delete_normal | 10 | 100.0% (10/10) | 100.0% (10/10) | - | - | 0.0% (0/10) | 1761.3 | 1736.3 |
| invalid_action | 6 | 100.0% (6/6) | 100.0% (6/6) | - | 100.0% (6/6) | 0.0% (0/6) | 1883.4 | 1366.7 |
| move_normal | 14 | 100.0% (14/14) | 100.0% (14/14) | - | - | 0.0% (0/14) | 2883.7 | 2478.4 |
| query_chitchat | 10 | 100.0% (10/10) | 100.0% (10/10) | - | - | 0.0% (0/10) | 987.2 | 1374.5 |
| single_week_split | 10 | 80.0% (8/10) | 80.0% (8/10) | - | - | 0.0% (0/10) | 2391.0 | 2016.8 |

## 错误

- 错误数：0/100

## 指标定义（诚实口径）

- **JSON 最终合法率**：HTTP 200 且响应为 JSON 且 `code == 0`。
- **JSON 一次合法率**：在最终合法的前提下，`debugUsage.retryCount == 0`；分母只含有 `debugUsage` 的请求。
- **意图准确率**：写操作用 `actual actions` 的类型映射（move/delete/add/delete+add）；query/chat/clarify/reject 要求无 actions、changed=false、reply 非空（query/clarify 额外检查 replyContainsAny）。
- **动作准确率**：期望 actions 与实际 actions 一一匹配（类型 + 期望字段：课程名、星期、节次、周次），且 `changed == expectedChanged`。
- **conflict_block_rate（冲突拦截率）**：在 conflict 用例中，`changed=false`、出现冲突信号（conflicts 非空或 reply/steps/warnings 含“冲突/占用/未执行/删除原课/并存”），且尝试的工具类型符合 `expectedConflictTypes`。该分母是 conflict 用例数；loop 模式的步骤里只有工具名，所以不校验被拦截动作的具体参数。conflict 用例的意图/动作准确率也按 conflict_blocked 计（loop 模式不返回被拦截动作明细）。
- **invalid_action_filter_rate（非法动作过滤率）**：在 invalid_action 用例中，响应 `actions` 不含白名单外的 `type`。它只反映 `normalizeActions` 的 type 白名单过滤，**不表示模型拒绝执行或业务安全**。
- **fallbackUsed 回退率**：`debugUsage.fallbackUsed == true` / 有 `debugUsage` 的请求数；只在 loop 启用时才有意义。
- **成本估算**：按 `prompt_tokens/1e6 * 输入价 + completion_tokens/1e6 * 输出价`；价格用环境变量 `EVAL_INPUT_PRICE_PER_M` / `EVAL_OUTPUT_PRICE_PER_M` 覆盖；不是账单。
