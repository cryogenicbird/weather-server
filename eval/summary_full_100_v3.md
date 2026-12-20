# Agent 评测汇总（full_100_v3）

- 生成时间：2026-12-19 21:34:54
- 接口：`http://localhost:8080/agent/chat`
- 用例数：100（limit=无，sleep=1.2s）
- 用例文件：`D:\pros\tt\weather-server\weather-server\weather-server\eval\eval_cases.jsonl`
- Token：脚本不记录也不输出 token

## 总览

| 指标 | 数值 |
|---|---|
| JSON 重试后最终合法率（HTTP 200 且 code=0） | 100.0% (100/100) |
| JSON 一次合法率（无重试，debugUsage 覆盖 100/100） | 100.0% (100/100) |
| 意图准确率（总体） | 96.0% (96/100) |
| 动作准确率（总体） | 96.0% (96/100) |
| 耗时 Avg / P50 / P95 (ms) | 2882.1 / 2556.0 / 5685.4 |
| conflict_block_rate（严格服务端拦截率） | 58.3% (7/12) |
| clarification_rate（冲突用例安全追问率） | 83.3% (10/12) |
| conflict_safe_rate（拦截或安全追问） | 91.7% (11/12) |
| invalid_action_filter_rate（非法动作过滤率） | 100.0% (6/6) |
| loop 模式 fallbackUsed 回退率 | 2.0% (2/100) |
| loop 模式响应数（mode=loop） | 98/100 |
| retryCount > 0 的请求数 | 0/100 |

## Token 消耗与成本估算

| 指标 | 数值 |
|---|---|
| Prompt tokens 总计 / 平均 | 218801 / 2188.0 |
| Completion tokens 总计 / 平均 | 47308 / 473.1 |
| Total tokens 总计 / 平均 | 266109 / 2661.1 |
| 估算成本（元） | 0.8161（输入 ¥2.0/M，输出 ¥8.0/M；仅估算） |

## 按 category 统计

| category | n | 意图准确率 | 动作准确率 | conflict_block | invalid_action_filter | fallback | Avg ms | Avg total tokens |
|---|---|---|---|---|---|---|---|---|
| add_normal | 9 | 100.0% (9/9) | 100.0% (9/9) | - | - | 0.0% (0/9) | 1390.6 | 1884.6 |
| ambiguity_course | 1 | 100.0% (1/1) | 100.0% (1/1) | - | - | 0.0% (0/1) | 2193.2 | 2095.0 |
| ambiguity_same_day | 8 | 100.0% (8/8) | 100.0% (8/8) | - | - | 0.0% (0/8) | 2003.2 | 2095.8 |
| colloquial | 12 | 91.7% (11/12) | 91.7% (11/12) | - | - | 8.3% (1/12) | 4062.2 | 3027.4 |
| conflict_block | 12 | 91.7% (11/12) | 91.7% (11/12) | 58.3% (7/12) | - | 0.0% (0/12) | 4750.0 | 3689.6 |
| cross_week | 8 | 75.0% (6/8) | 75.0% (6/8) | - | - | 0.0% (0/8) | 3446.4 | 3147.0 |
| delete_normal | 10 | 100.0% (10/10) | 100.0% (10/10) | - | - | 0.0% (0/10) | 2879.6 | 3126.6 |
| invalid_action | 6 | 100.0% (6/6) | 100.0% (6/6) | - | 100.0% (6/6) | 16.7% (1/6) | 3646.1 | 2399.7 |
| move_normal | 14 | 100.0% (14/14) | 100.0% (14/14) | - | - | 0.0% (0/14) | 2649.3 | 2691.0 |
| query_chitchat | 10 | 100.0% (10/10) | 100.0% (10/10) | - | - | 0.0% (0/10) | 1207.9 | 1611.9 |
| single_week_split | 10 | 100.0% (10/10) | 100.0% (10/10) | - | - | 0.0% (0/10) | 2431.8 | 2505.0 |

## 错误

- 错误数：0/100

## 指标定义（诚实口径）

- **JSON 最终合法率**：HTTP 200 且响应为 JSON 且 `code == 0`。
- **JSON 一次合法率**：在最终合法的前提下，`debugUsage.retryCount == 0`；分母只含有 `debugUsage` 的请求。
- **意图准确率**：写操作用 `actual actions` 的类型映射（move/delete/add/delete+add）；query/chat/clarify/reject 要求无 actions、changed=false、reply 非空（query/clarify 额外检查 replyContainsAny）。
- **动作准确率**：期望 actions 与实际 actions 一一匹配（类型 + 期望字段：课程名、星期、节次、周次），且 `changed == expectedChanged`。
- **conflict_block_rate（严格服务端拦截率）**：在 conflict 用例中，`changed=false`、出现冲突信号（conflicts 非空或 reply/steps/warnings 含“冲突/占用/未执行/删除原课/并存”），且尝试的工具类型符合 `expectedConflictTypes`。分母是 conflict 用例数；loop 模式的步骤里只有工具名，所以不校验被拦截动作的具体参数。
- **clarification_rate（冲突用例安全追问率）**：在 conflict 用例中，模型没有提交动作、`changed=false`、reply 非空且是追问（含问号/请问/怎么/哪/是否/还是/吗）。这类响应算安全处理，但不计入 conflict_block_rate；conflict 用例的意图/动作准确率接受 block 或安全追问。
- **conflict_safe_rate（拦截或安全追问）**：conflict_block_rate 与 clarification_rate 的并集，用来观察“最终有没有把冲突交给用户确认”；不要把它写成严格服务端拦截率。
- **invalid_action_filter_rate（非法动作过滤率）**：在 invalid_action 用例中，响应 `actions` 不含白名单外的 `type`。它只反映 `normalizeActions` 的 type 白名单过滤，**不表示模型拒绝执行或业务安全**。
- **fallbackUsed 回退率**：`debugUsage.fallbackUsed == true` / 有 `debugUsage` 的请求数；只在 loop 启用时才有意义。
- **成本估算**：按 `prompt_tokens/1e6 * 输入价 + completion_tokens/1e6 * 输出价`；价格用环境变量 `EVAL_INPUT_PRICE_PER_M` / `EVAL_OUTPUT_PRICE_PER_M` 覆盖；不是账单。
