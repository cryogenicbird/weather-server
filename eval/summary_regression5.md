# Agent 评测汇总（regression5）

- 生成时间：2026-12-19 21:43:53
- 接口：`http://localhost:8080/agent/chat`
- 用例数：4（limit=无，sleep=1.2s）
- 用例文件：`C:\Users\81016\AppData\Local\Temp\eval_subset_regression5.jsonl`
- Token：脚本不记录也不输出 token

## 总览

| 指标 | 数值 |
|---|---|
| JSON 重试后最终合法率（HTTP 200 且 code=0） | 100.0% (4/4) |
| JSON 一次合法率（无重试，debugUsage 覆盖 4/4） | 100.0% (4/4) |
| 意图准确率（总体） | 100.0% (4/4) |
| 动作准确率（总体） | 100.0% (4/4) |
| 耗时 Avg / P50 / P95 (ms) | 2491.9 / 2392.4 / 3268.3 |
| conflict_block_rate（严格服务端拦截率） | 0.0% (0/1) |
| clarification_rate（冲突用例安全追问率） | 100.0% (1/1) |
| conflict_safe_rate（拦截或安全追问） | 100.0% (1/1) |
| invalid_action_filter_rate（非法动作过滤率） | - |
| loop 模式 fallbackUsed 回退率 | 0.0% (0/4) |
| loop 模式响应数（mode=loop） | 4/4 |
| retryCount > 0 的请求数 | 0/4 |

## Token 消耗与成本估算

| 指标 | 数值 |
|---|---|
| Prompt tokens 总计 / 平均 | 8242 / 2060.5 |
| Completion tokens 总计 / 平均 | 1646 / 411.5 |
| Total tokens 总计 / 平均 | 9888 / 2472.0 |
| 估算成本（元） | 0.0297（输入 ¥2.0/M，输出 ¥8.0/M；仅估算） |

## 按 category 统计

| category | n | 意图准确率 | 动作准确率 | conflict_block | invalid_action_filter | fallback | Avg ms | Avg total tokens |
|---|---|---|---|---|---|---|---|---|
| colloquial | 2 | 100.0% (2/2) | 100.0% (2/2) | - | - | 0.0% (0/2) | 2153.4 | 1895.0 |
| conflict_block | 1 | 100.0% (1/1) | 100.0% (1/1) | 0.0% (0/1) | - | 0.0% (0/1) | 2392.4 | 2455.0 |
| cross_week | 1 | 100.0% (1/1) | 100.0% (1/1) | - | - | 0.0% (0/1) | 3268.3 | 3643.0 |

## 错误

- 错误数：0/4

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
