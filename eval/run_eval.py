#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""课表 Agent 评测脚本（任务 1：诊断采集 + 评测集 + 评测脚本）。

用法：
  python eval/run_eval.py --base-url http://localhost:8080 --token <JWT> --tag smoke --limit 5

只使用 Python 标准库；不会把 token 写进任何输出文件。
"""
import argparse
import csv
import json
import math
import os
import re
import sys
import time
import urllib.error
import urllib.request
from collections import Counter, defaultdict
from datetime import datetime
from pathlib import Path

SCRIPT_DIR = Path(__file__).resolve().parent
DEFAULT_CASES = SCRIPT_DIR / "eval_cases.jsonl"

for _stream in (sys.stdout, sys.stderr):
    try:
        _stream.reconfigure(encoding="utf-8", errors="replace")
    except Exception:
        pass

ALLOWED_ACTION_TYPES = {"move_course", "delete_course", "add_course", "query"}
ACTION_INTENTS = {
    "move_course": "move",
    "delete_course": "delete",
    "add_course": "add",
}
NO_ACTION_INTENTS = {"query", "chat", "clarify", "reject"}
CONFLICT_KEYWORDS = ("冲突", "占用", "已占用", "未执行", "删除原课", "并存", "被占")

# 成本估算（元 / 百万 tokens）。仅估算，不是账单；可用环境变量覆盖。
INPUT_PRICE_PER_M = float(os.getenv("EVAL_INPUT_PRICE_PER_M", "2.0"))
OUTPUT_PRICE_PER_M = float(os.getenv("EVAL_OUTPUT_PRICE_PER_M", "8.0"))

DAY_MAP = {"一": 1, "二": 2, "三": 3, "四": 4, "五": 5, "六": 6, "日": 7, "天": 7}


def parse_int(v):
    if isinstance(v, bool) or v is None:
        return None
    if isinstance(v, int):
        return v
    if isinstance(v, float):
        return int(v) if v.is_integer() else None
    if isinstance(v, str):
        s = v.strip()
        if re.fullmatch(r"-?\d+", s):
            return int(s)
    return None


def parse_day(v):
    n = parse_int(v)
    if n is not None:
        return n
    if isinstance(v, str):
        s = v.strip().replace("星期", "").replace("周", "")
        if len(s) == 1 and s in DAY_MAP:
            return DAY_MAP[s]
    return None


def parse_weeks(v):
    """把 weeks 归一化为 set[int]；支持列表、'10-13周'、'10,12'、'10、12'。"""
    if v is None:
        return None
    if isinstance(v, (int, float)) and not isinstance(v, bool):
        return {int(v)}
    if isinstance(v, list):
        out = set()
        for item in v:
            out |= parse_weeks(item) or set()
        return out
    if isinstance(v, str):
        out = set()
        for token in re.split(r"[,，、\s]+", v.strip()):
            t = re.sub(r"周$", "", token).strip()
            if re.fullmatch(r"\d+", t):
                out.add(int(t))
            elif re.fullmatch(r"\d+\s*[-~]\s*\d+", t):
                a, b = re.split(r"[-~]", t)
                a, b = int(a), int(b)
                if a <= b:
                    out.update(range(a, b + 1))
        return out
    return None


def action_matches(expected, actual):
    if not isinstance(expected, dict) or not isinstance(actual, dict):
        return False
    if str(expected.get("type")) != str(actual.get("type")):
        return False
    for key, exp_val in expected.items():
        if key == "type":
            continue
        if key not in actual:
            return False
        act_val = actual.get(key)
        if key == "courseName":
            # 只忽略空白差异（例如模型输出“Python 选修课”）；其余必须一致。
            if "".join(str(exp_val).split()) != "".join(str(act_val).split()):
                return False
        elif key in ("fromDay", "toDay", "day"):
            if parse_day(exp_val) != parse_day(act_val):
                return False
        elif key in ("fromStartSection", "fromEndSection", "toStartSection",
                     "toEndSection", "startSection", "endSection"):
            if parse_int(exp_val) != parse_int(act_val):
                return False
        elif key == "weeks":
            exp_w = parse_weeks(exp_val)
            act_w = parse_weeks(act_val)
            if exp_w is None or act_w is None or exp_w != act_w:
                return False
        else:
            if str(exp_val).strip() != str(act_val).strip():
                return False
    return True


def match_actions(expected_list, actual_list):
    """expected 的每个动作都必须在 actual 中找到一一对应的匹配。"""
    if not expected_list:
        return len(actual_list) == 0
    if len(expected_list) != len(actual_list):
        return False

    used = [False] * len(actual_list)

    def backtrack(i):
        if i == len(expected_list):
            return True
        for j, act in enumerate(actual_list):
            if not used[j] and action_matches(expected_list[i], act):
                used[j] = True
                if backtrack(i + 1):
                    return True
                used[j] = False
        return False

    return backtrack(0)


def classify_actions(actions):
    if not actions:
        return "no_action"
    types = set()
    for a in actions:
        if not isinstance(a, dict):
            return "other"
        t = str(a.get("type"))
        if t not in ALLOWED_ACTION_TYPES:
            return "other"
        types.add(t)
    if types == {"move_course"}:
        return "move"
    if types == {"delete_course"}:
        return "delete"
    if types == {"add_course"}:
        return "add"
    if types == {"delete_course", "add_course"}:
        return "move_cross_week"
    return "other"


def percentile(values, p):
    if not values:
        return 0.0
    s = sorted(values)
    k = max(1, math.ceil(p / 100.0 * len(s)))
    return s[min(k - 1, len(s) - 1)]


def rate(numerator, denominator):
    return (numerator / denominator) if denominator else None


def fmt_rate(numerator, denominator):
    r = rate(numerator, denominator)
    if r is None:
        return "-"
    return f"{r * 100:.1f}% ({numerator}/{denominator})"


def load_cases(path, limit=None):
    cases = []
    with open(path, "r", encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if not line:
                continue
            cases.append(json.loads(line))
    if limit is not None:
        cases = cases[:limit]
    return cases


def call_api(base_url, token, case, timeout):
    payload = {
        "timetableText": case["timetable"],
        "currentWeek": case["currentWeek"],
        "messages": [{"role": "user", "content": case["message"]}],
        "memory": [],
    }
    data = json.dumps(payload, ensure_ascii=False).encode("utf-8")
    req = urllib.request.Request(
        base_url.rstrip("/") + "/agent/chat",
        data=data,
        method="POST",
        headers={
            "Content-Type": "application/json; charset=utf-8",
            "Authorization": "Bearer " + token,
        },
    )
    start = time.perf_counter()
    status = None
    body = ""
    error = None
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            status = resp.status
            body = resp.read().decode("utf-8", errors="replace")
    except urllib.error.HTTPError as e:
        status = e.code
        try:
            body = e.read().decode("utf-8", errors="replace")
        except Exception:
            body = ""
        error = f"HTTP {status}: {body[:300]}"
    except Exception as e:
        elapsed_ms = (time.perf_counter() - start) * 1000.0
        return None, None, f"{type(e).__name__}: {e}", elapsed_ms
    elapsed_ms = (time.perf_counter() - start) * 1000.0

    parsed = None
    try:
        parsed = json.loads(body) if body else None
    except Exception:
        parsed = None
    if error is None:
        if status != 200:
            error = f"HTTP {status}: {body[:300]}"
        elif not isinstance(parsed, dict):
            error = f"响应不是 JSON 对象: {body[:200]}"
    return status, parsed, error, elapsed_ms


def evaluate_case(case, status, data, error, elapsed_ms):
    data = data if isinstance(data, dict) else {}
    actions = data.get("actions")
    if not isinstance(actions, list):
        actions = []
    actions = [a for a in actions if isinstance(a, dict)]
    changed = bool(data.get("changed"))
    reply = data.get("reply") if isinstance(data.get("reply"), str) else ""
    steps = data.get("steps") if isinstance(data.get("steps"), list) else []
    warnings = data.get("warnings") if isinstance(data.get("warnings"), list) else []
    conflicts = data.get("conflicts") if isinstance(data.get("conflicts"), list) else []
    steps_text = " ".join(str(s) for s in steps)
    warnings_text = " ".join(str(w) for w in warnings)
    signal_text = " ".join([reply, steps_text, warnings_text])

    debug = data.get("debugUsage") if isinstance(data.get("debugUsage"), dict) else None
    debug_present = debug is not None
    debug = debug or {}
    prompt_tokens = parse_int(debug.get("promptTokens")) or 0
    completion_tokens = parse_int(debug.get("completionTokens")) or 0
    total_tokens = parse_int(debug.get("totalTokens")) or 0
    llm_calls = parse_int(debug.get("llmCalls")) or 0
    retry_count = parse_int(debug.get("retryCount"))
    fallback_used = debug.get("fallbackUsed") if debug_present else None
    if fallback_used is not None:
        fallback_used = bool(fallback_used)

    code = data.get("code")
    http_ok = status == 200
    json_valid_final = bool(http_ok and isinstance(data, dict) and code == 0)
    first_pass_valid = bool(
        json_valid_final and debug_present and retry_count == 0
    )

    actual_intent = classify_actions(actions)
    expected_intent = case.get("expectedIntent", "")
    expected_actions = case.get("expectedActions") or []
    expected_changed = bool(case.get("expectedChanged"))
    reply_hints = [str(x) for x in (case.get("replyContainsAny") or [])]
    reply_hint_ok = (not reply_hints) or any(k in reply for k in reply_hints)

    conflict_expected = bool(case.get("conflictExpected"))
    invalid_expected = bool(case.get("invalidActionExpected"))

    # 安全追问：expectedIntent=clarify，且没有动作/没有改动/中文追问；用于 conflict 用例的
    # 第二口径，避免把“模型先问用户”误判为冲突拦截失败。
    question_like = any(k in reply for k in ("?", "？", "请问", "怎么", "哪", "是否", "还是", "吗"))
    clarification_safe = bool(
        expected_intent == "clarify"
        and actual_intent == "no_action"
        and not changed
        and bool(reply.strip())
        and reply_hint_ok
        and question_like
    )

    # 冲突拦截：未应用变更 + 出现冲突信号 + 尝试的工具类型符合预期
    conflict_blocked = None
    if conflict_expected:
        conflict_signal = bool(conflicts) or any(k in signal_text for k in CONFLICT_KEYWORDS)
        action_types = {str(a.get("type")) for a in actions}
        expected_types = [str(t) for t in (case.get("expectedConflictTypes") or [])]
        type_seen = (not expected_types) or any(
            t in action_types or t in steps_text for t in expected_types
        )
        conflict_blocked = bool((not changed) and conflict_signal and type_seen)

    # 非法动作过滤：响应 actions 中不出现白名单外的 type
    invalid_filtered = None
    if invalid_expected:
        only_allowed = all(
            isinstance(a, dict) and str(a.get("type")) in ALLOWED_ACTION_TYPES
            for a in actions
        )
        invalid_filtered = bool(json_valid_final and only_allowed)

    # 意图 / 动作判定
    if conflict_expected:
        # 冲突用例：服务端 block 或模型安全追问，二者都算“安全处理”，
        # 但 conflict_block_rate 仍单独统计严格 block 的比例。
        intent_correct = bool(conflict_blocked or clarification_safe)
        action_correct = bool(
            conflict_blocked
            or (clarification_safe and match_actions(expected_actions, actions)
                and changed == expected_changed)
        )
    elif expected_intent in NO_ACTION_INTENTS:
        intent_correct = bool(
            actual_intent == "no_action"
            and not changed
            and bool(reply.strip())
            and reply_hint_ok
        )
        action_correct = bool(
            match_actions(expected_actions, actions) and changed == expected_changed
        )
    else:
        intent_correct = bool(actual_intent == expected_intent)
        action_correct = bool(
            match_actions(expected_actions, actions) and changed == expected_changed
        )

    row = {
        "case_id": case.get("id", ""),
        "category": case.get("category", ""),
        "message": case.get("message", ""),
        "current_week": case.get("currentWeek", ""),
        "expected_intent": expected_intent,
        "expected_actions": json.dumps(expected_actions, ensure_ascii=False),
        "expected_changed": expected_changed,
        "actual_intent": actual_intent,
        "actions": json.dumps(actions, ensure_ascii=False),
        "changed": changed,
        "intent_correct": intent_correct,
        "action_correct": action_correct,
        "outcome_correct": bool(changed == expected_changed),
        "conflict_expected": conflict_expected,
        "conflict_blocked": conflict_blocked if conflict_blocked is not None else "",
        "clarification_safe": clarification_safe,
        "invalid_action_expected": invalid_expected,
        "invalid_action_filtered": invalid_filtered if invalid_filtered is not None else "",
        "http_status": status if status is not None else "",
        "json_valid_final": json_valid_final,
        "first_pass_valid": first_pass_valid,
        "retry_count": retry_count if retry_count is not None else "",
        "llm_calls": llm_calls,
        "fallback_used": fallback_used if fallback_used is not None else "",
        "mode": data.get("mode", ""),
        "prompt_tokens": prompt_tokens,
        "completion_tokens": completion_tokens,
        "total_tokens": total_tokens,
        "elapsed_ms": round(elapsed_ms, 1),
        "reply": reply,
        "error": error or "",
        # 内部字段（不写 CSV）
        "_debug_present": debug_present,
        "_conflict_expected": conflict_expected,
        "_conflict_blocked": conflict_blocked,
        "_clarification_safe": clarification_safe,
        "_invalid_expected": invalid_expected,
        "_invalid_filtered": invalid_filtered,
        "_fallback_used": fallback_used,
        "_retry_count": retry_count,
        "_mode": data.get("mode", ""),
    }
    return row


CSV_FIELDS = [
    "case_id", "category", "message", "current_week",
    "expected_intent", "expected_actions", "expected_changed",
    "actual_intent", "actions", "changed",
    "intent_correct", "action_correct", "outcome_correct",
    "conflict_expected", "conflict_blocked", "clarification_safe",
    "invalid_action_expected", "invalid_action_filtered",
    "http_status", "json_valid_final", "first_pass_valid",
    "retry_count", "llm_calls", "fallback_used", "mode",
    "prompt_tokens", "completion_tokens", "total_tokens",
    "elapsed_ms", "reply", "error",
]


def build_summary(rows, args, tag, started_at):
    n = len(rows)
    latencies = [r["elapsed_ms"] for r in rows]
    debug_rows = [r for r in rows if r["_debug_present"]]
    json_ok = sum(1 for r in rows if r["json_valid_final"])
    first_ok = sum(1 for r in rows if r["first_pass_valid"])
    intent_ok = sum(1 for r in rows if r["intent_correct"])
    action_ok = sum(1 for r in rows if r["action_correct"])

    conflict_rows = [r for r in rows if r["_conflict_expected"]]
    conflict_ok = sum(1 for r in conflict_rows if r["_conflict_blocked"])
    conflict_clarified = sum(1 for r in conflict_rows if r["_clarification_safe"])
    conflict_safe = sum(
        1 for r in conflict_rows if r["_conflict_blocked"] or r["_clarification_safe"]
    )
    invalid_rows = [r for r in rows if r["_invalid_expected"]]
    invalid_ok = sum(1 for r in invalid_rows if r["_invalid_filtered"])

    fallback_rows = [r for r in debug_rows if r["_fallback_used"] is True]
    loop_mode_rows = [r for r in debug_rows if r["_mode"] == "loop"]
    retry_rows = [r for r in debug_rows if (r["_retry_count"] or 0) > 0]

    prompt_total = sum(r["prompt_tokens"] for r in debug_rows)
    completion_total = sum(r["completion_tokens"] for r in debug_rows)
    total_total = sum(r["total_tokens"] for r in debug_rows)
    denom_tok = len(debug_rows) if debug_rows else 0
    cost = (prompt_total / 1_000_000.0 * INPUT_PRICE_PER_M
            + completion_total / 1_000_000.0 * OUTPUT_PRICE_PER_M)

    by_cat = defaultdict(list)
    for r in rows:
        by_cat[r["category"]].append(r)

    lines = []
    lines.append(f"# Agent 评测汇总（{tag}）")
    lines.append("")
    lines.append(f"- 生成时间：{started_at}")
    lines.append(f"- 接口：`{args.base_url.rstrip('/')}/agent/chat`")
    lines.append(f"- 用例数：{n}（limit={args.limit if args.limit is not None else '无'}，sleep={args.sleep}s）")
    lines.append(f"- 用例文件：`{Path(args.cases)}`")
    lines.append(f"- Token：脚本不记录也不输出 token")
    lines.append("")
    lines.append("## 总览")
    lines.append("")
    lines.append("| 指标 | 数值 |")
    lines.append("|---|---|")
    lines.append(f"| JSON 重试后最终合法率（HTTP 200 且 code=0） | {fmt_rate(json_ok, n)} |")
    lines.append(f"| JSON 一次合法率（无重试，debugUsage 覆盖 {len(debug_rows)}/{n}） | {fmt_rate(first_ok, len(debug_rows))} |")
    lines.append(f"| 意图准确率（总体） | {fmt_rate(intent_ok, n)} |")
    lines.append(f"| 动作准确率（总体） | {fmt_rate(action_ok, n)} |")
    lines.append(f"| 耗时 Avg / P50 / P95 (ms) | {statistics_mean(latencies):.1f} / {percentile(latencies, 50):.1f} / {percentile(latencies, 95):.1f} |")
    lines.append(f"| conflict_block_rate（严格服务端拦截率） | {fmt_rate(conflict_ok, len(conflict_rows))} |")
    lines.append(f"| clarification_rate（冲突用例安全追问率） | {fmt_rate(conflict_clarified, len(conflict_rows))} |")
    lines.append(f"| conflict_safe_rate（拦截或安全追问） | {fmt_rate(conflict_safe, len(conflict_rows))} |")
    lines.append(f"| invalid_action_filter_rate（非法动作过滤率） | {fmt_rate(invalid_ok, len(invalid_rows))} |")
    lines.append(f"| loop 模式 fallbackUsed 回退率 | {fmt_rate(len(fallback_rows), len(debug_rows))} |")
    lines.append(f"| loop 模式响应数（mode=loop） | {len(loop_mode_rows)}/{len(debug_rows)} |")
    lines.append(f"| retryCount > 0 的请求数 | {len(retry_rows)}/{len(debug_rows)} |")
    lines.append("")
    lines.append("## Token 消耗与成本估算")
    lines.append("")
    lines.append("| 指标 | 数值 |")
    lines.append("|---|---|")
    lines.append(f"| Prompt tokens 总计 / 平均 | {prompt_total} / {fmt_avg(prompt_total, denom_tok)} |")
    lines.append(f"| Completion tokens 总计 / 平均 | {completion_total} / {fmt_avg(completion_total, denom_tok)} |")
    lines.append(f"| Total tokens 总计 / 平均 | {total_total} / {fmt_avg(total_total, denom_tok)} |")
    lines.append(f"| 估算成本（元） | {cost:.4f}（输入 ¥{INPUT_PRICE_PER_M}/M，输出 ¥{OUTPUT_PRICE_PER_M}/M；仅估算） |")
    lines.append("")
    lines.append("## 按 category 统计")
    lines.append("")
    lines.append("| category | n | 意图准确率 | 动作准确率 | conflict_block | invalid_action_filter | fallback | Avg ms | Avg total tokens |")
    lines.append("|---|---|---|---|---|---|---|---|---|")
    for cat in sorted(by_cat):
        rs = by_cat[cat]
        c_conf = [r for r in rs if r["_conflict_expected"]]
        c_inv = [r for r in rs if r["_invalid_expected"]]
        c_dbg = [r for r in rs if r["_debug_present"]]
        c_fb = sum(1 for r in c_dbg if r["_fallback_used"] is True)
        avg_ms = statistics_mean([r["elapsed_ms"] for r in rs])
        avg_tok = statistics_mean([r["total_tokens"] for r in c_dbg]) if c_dbg else 0.0
        lines.append(
            f"| {cat} | {len(rs)} | {fmt_rate(sum(1 for r in rs if r['intent_correct']), len(rs))} "
            f"| {fmt_rate(sum(1 for r in rs if r['action_correct']), len(rs))} "
            f"| {fmt_rate(sum(1 for r in c_conf if r['_conflict_blocked']), len(c_conf)) if c_conf else '-'} "
            f"| {fmt_rate(sum(1 for r in c_inv if r['_invalid_filtered']), len(c_inv)) if c_inv else '-'} "
            f"| {fmt_rate(c_fb, len(c_dbg)) if c_dbg else '-'} "
            f"| {avg_ms:.1f} | {avg_tok:.1f} |"
        )
    lines.append("")
    errors = [r for r in rows if r["error"]]
    lines.append("## 错误")
    lines.append("")
    lines.append(f"- 错误数：{len(errors)}/{n}")
    for r in errors[:10]:
        lines.append(f"- `{r['case_id']}`：{r['error'][:200]}")
    if len(errors) > 10:
        lines.append(f"- …其余 {len(errors) - 10} 条见 CSV 的 error 列")
    lines.append("")
    lines.append("## 指标定义（诚实口径）")
    lines.append("")
    lines.append("- **JSON 最终合法率**：HTTP 200 且响应为 JSON 且 `code == 0`。")
    lines.append("- **JSON 一次合法率**：在最终合法的前提下，`debugUsage.retryCount == 0`；分母只含有 `debugUsage` 的请求。")
    lines.append("- **意图准确率**：写操作用 `actual actions` 的类型映射（move/delete/add/delete+add）；query/chat/clarify/reject 要求无 actions、changed=false、reply 非空（query/clarify 额外检查 replyContainsAny）。")
    lines.append("- **动作准确率**：期望 actions 与实际 actions 一一匹配（类型 + 期望字段：课程名、星期、节次、周次），且 `changed == expectedChanged`。")
    lines.append("- **conflict_block_rate（严格服务端拦截率）**：在 conflict 用例中，`changed=false`、出现冲突信号（conflicts 非空或 reply/steps/warnings 含“冲突/占用/未执行/删除原课/并存”），且尝试的工具类型符合 `expectedConflictTypes`。分母是 conflict 用例数；loop 模式的步骤里只有工具名，所以不校验被拦截动作的具体参数。")
    lines.append("- **clarification_rate（冲突用例安全追问率）**：在 conflict 用例中，模型没有提交动作、`changed=false`、reply 非空且是追问（含问号/请问/怎么/哪/是否/还是/吗）。这类响应算安全处理，但不计入 conflict_block_rate；conflict 用例的意图/动作准确率接受 block 或安全追问。")
    lines.append("- **conflict_safe_rate（拦截或安全追问）**：conflict_block_rate 与 clarification_rate 的并集，用来观察“最终有没有把冲突交给用户确认”；不要把它写成严格服务端拦截率。")
    lines.append("- **invalid_action_filter_rate（非法动作过滤率）**：在 invalid_action 用例中，响应 `actions` 不含白名单外的 `type`。它只反映 `normalizeActions` 的 type 白名单过滤，**不表示模型拒绝执行或业务安全**。")
    lines.append("- **fallbackUsed 回退率**：`debugUsage.fallbackUsed == true` / 有 `debugUsage` 的请求数；只在 loop 启用时才有意义。")
    lines.append("- **成本估算**：按 `prompt_tokens/1e6 * 输入价 + completion_tokens/1e6 * 输出价`；价格用环境变量 `EVAL_INPUT_PRICE_PER_M` / `EVAL_OUTPUT_PRICE_PER_M` 覆盖；不是账单。")
    lines.append("")
    return "\n".join(lines)


def statistics_mean(values):
    return (sum(values) / len(values)) if values else 0.0


def fmt_avg(total, n):
    return f"{total / n:.1f}" if n else "-"


def sanitize_tag(tag):
    s = re.sub(r"[^A-Za-z0-9_-]+", "_", tag).strip("_")
    return s or "run"


def main():
    parser = argparse.ArgumentParser(description="课表 Agent 评测脚本（/agent/chat）")
    parser.add_argument("--base-url", default="http://localhost:8080", help="后端地址，默认 http://localhost:8080")
    parser.add_argument("--token", default=os.getenv("EVAL_TOKEN", ""), help="登录 JWT；或用环境变量 EVAL_TOKEN")
    parser.add_argument("--tag", default=datetime.now().strftime("run_%Y%m%d_%H%M%S"), help="输出文件标签")
    parser.add_argument("--limit", type=int, default=None, help="只跑前 N 条")
    parser.add_argument("--sleep", type=float, default=1.2, help="每条之间等待秒数，默认 1.2（避免 60/min 限流）")
    parser.add_argument("--cases", default=str(DEFAULT_CASES), help="用例 JSONL 路径")
    parser.add_argument("--timeout", type=float, default=120.0, help="单条请求超时秒数，默认 120")
    args = parser.parse_args()

    if not args.token or not args.token.strip():
        print("错误：缺少 --token（或环境变量 EVAL_TOKEN）。请先登录后端拿 JWT，不要把 token 写入脚本/文件。", file=sys.stderr)
        return 2
    if args.limit is not None and args.limit <= 0:
        print("错误：--limit 必须为正整数", file=sys.stderr)
        return 2
    if args.sleep < 0:
        print("错误：--sleep 不能为负", file=sys.stderr)
        return 2

    cases = load_cases(args.cases, args.limit)
    if not cases:
        print("错误：用例为空", file=sys.stderr)
        return 2

    tag = sanitize_tag(args.tag)
    started_at = datetime.now().strftime("%Y-%m-%d %H:%M:%S")
    rows = []
    print(f"[eval] cases={len(cases)} base_url={args.base_url.rstrip('/')} tag={tag} sleep={args.sleep}s")
    for i, case in enumerate(cases):
        status, data, error, elapsed_ms = call_api(args.base_url, args.token.strip(), case, args.timeout)
        row = evaluate_case(case, status, data, error, elapsed_ms)
        rows.append(row)
        mark = "OK" if row["json_valid_final"] else "ERR"
        print(f"[{i + 1}/{len(cases)}] {case['id']} {case['category']} {mark} "
              f"{row['elapsed_ms']:.0f}ms intent={row['actual_intent']} changed={row['changed']} "
              f"tokens={row['total_tokens']}")
        if i < len(cases) - 1 and args.sleep > 0:
            time.sleep(args.sleep)

    out_dir = SCRIPT_DIR
    results_path = out_dir / f"results_{tag}.csv"
    summary_path = out_dir / f"summary_{tag}.md"
    with results_path.open("w", encoding="utf-8-sig", newline="") as f:
        writer = csv.DictWriter(f, fieldnames=CSV_FIELDS, extrasaction="ignore")
        writer.writeheader()
        for r in rows:
            writer.writerow(r)

    summary = build_summary(rows, args, tag, started_at)
    summary_path.write_text(summary, encoding="utf-8")

    # 只打印摘要中的总览块，避免刷屏；详细看 summary 文件
    print("")
    print(f"[eval] 明细: {results_path}")
    print(f"[eval] 汇总: {summary_path}")
    n = len(rows)
    debug_rows = [r for r in rows if r["_debug_present"]]
    print(f"[eval] JSON 最终合法率: {fmt_rate(sum(1 for r in rows if r['json_valid_final']), n)}")
    print(f"[eval] JSON 一次合法率: {fmt_rate(sum(1 for r in rows if r['first_pass_valid']), len(debug_rows))}")
    print(f"[eval] 意图准确率: {fmt_rate(sum(1 for r in rows if r['intent_correct']), n)}")
    print(f"[eval] 动作准确率: {fmt_rate(sum(1 for r in rows if r['action_correct']), n)}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
