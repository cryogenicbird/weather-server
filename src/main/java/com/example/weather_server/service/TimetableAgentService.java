package com.example.weather_server.service;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import tools.jackson.databind.ObjectMapper;

/**
 * 课表调整助手：LLM 只负责"理解意图并输出结构化动作"，
 * 服务端负责"校验 + 确定性执行"。LLM 的幻觉不会直接写坏课表。
 */
@Service
public class TimetableAgentService {

    private static final String[] DAY_NAMES = {"", "一", "二", "三", "四", "五", "六", "日"};
    private static final Map<String, Integer> DAY_INDEX =
        Map.of("一", 1, "二", 2, "三", 3, "四", 4, "五", 5, "六", 6, "日", 7);

    /** 课表行：周X 课程名 老师 A-B节 教室 C-D周 */
    private static final Pattern LINE = Pattern.compile(
        "^周([一二三四五六日])\\s+(\\S+)\\s+(\\S+)\\s+(\\d+)(?:-(\\d+))?节\\s+(\\S+)\\s+(\\d+)(?:-(\\d+))?周$");

    private static final Set<String> ALLOWED_ACTIONS =
        Set.of("move_course", "delete_course", "add_course", "query");

    /** 循环模式下允许模型调用的工具 */
    private static final Set<String> ALLOWED_LOOP_TOOLS =
        Set.of("query", "move_course", "delete_course", "add_course");

    private static final Logger log = LoggerFactory.getLogger(TimetableAgentService.class);
    private static final int MAX_LOOP_STEPS = 5;
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter NOW_FMT =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm EEEE", Locale.CHINA);

    /** 当前准确时间（模型本身不知道今天几号，必须在 prompt 里给） */
    private static String nowText() {
        return LocalDateTime.now(ZONE).format(NOW_FMT);
    }

    private final LlmClient llmClient;

    /** 实验开关：开工具循环；异常自动回退单轮 workflow */
    @Value("${agent.loop.enabled:false}")
    private boolean loopEnabled;

    public TimetableAgentService(LlmClient llmClient) {
        this.llmClient = llmClient;
    }

    record Course(int day, String name, String teacher, int startSection, int endSection,
                  String location, int startWeek, int endWeek) {
        String toLine() {
            String sec = startSection == endSection
                ? startSection + "节" : startSection + "-" + endSection + "节";
            String wk = startWeek == endWeek
                ? startWeek + "周" : startWeek + "-" + endWeek + "周";
            return "周" + DAY_NAMES[day] + " " + name + " " + teacher + " "
                + sec + " " + location + " " + wk;
        }
    }

    record ApplyResult(boolean changed, String text, List<String> warnings,
                       List<Map<String, Object>> conflicts) {}

    public Map<String, Object> chat(String timetableText, Integer currentWeek,
                                    List<Map<String, String>> messages) {
        return chat(timetableText, currentWeek, messages, List.of());
    }

    public Map<String, Object> chat(String timetableText, Integer currentWeek,
                                    List<Map<String, String>> messages,
                                    List<String> memory) {
        if (loopEnabled) {
            try {
                return chatWithLoop(timetableText, currentWeek, messages, memory);
            } catch (Exception e) {
                LlmCallRecorder.markFallback();
                log.warn("agent 工具循环失败，回退单轮 workflow", e);
            }
        }
        return chatSingle(timetableText, currentWeek, messages, memory);
    }

    private Map<String, Object> chatSingle(String timetableText, Integer currentWeek,
                                           List<Map<String, String>> messages,
                                           List<String> memory) {
        int week = (currentWeek == null || currentWeek < 1) ? 1 : currentWeek;
        Map<String, Object> parsed = chatJsonWithRetry(SYSTEM_PROMPT,
            buildUserContent(timetableText, week, messages, memory), p -> {
                if (!p.containsKey("reply") && !p.containsKey("actions")) {
                    throw new IllegalArgumentException("缺少 reply/actions");
                }
            });

        String reply = String.valueOf(parsed.getOrDefault("reply", ""));
        List<Map<String, Object>> actions = normalizeActions(parsed.get("actions"));
        List<String> memoryUpdates = toStringList(parsed.get("memory"));

        ApplyResult result;
        try {
            result = applyActions(timetableText == null ? "" : timetableText, week, actions);
        } catch (IllegalArgumentException e) {
            result = new ApplyResult(false, timetableText == null ? "" : timetableText,
                List.of(e.getMessage()), List.of());
        }

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("code", 0);
        // 课表版本：前端确认提案前比对，防止基于旧课表落盘
        resp.put("baseVersion", timetableText == null ? 0 : timetableText.hashCode());
        // 诊断字段：full = 单轮模式（prompt 带完整课表）；loop 模式返回 catalog
        resp.put("promptMode", "full");
        resp.put("reply", reply);
        resp.put("actions", actions);
        resp.put("memoryUpdates", memoryUpdates);
        resp.put("changed", result.changed());
        resp.put("warnings", result.warnings());
        resp.put("conflicts", result.conflicts());
        if (result.changed()) {
            resp.put("newTimetableText", result.text());
        }
        return resp;
    }

    // ---------- 工具循环（实验：agent.loop.enabled=true 时启用） ----------

    Map<String, Object> chatWithLoop(String timetableText, Integer currentWeek,
                                     List<Map<String, String>> messages) {
        return chatWithLoop(timetableText, currentWeek, messages, List.of());
    }

    Map<String, Object> chatWithLoop(String timetableText, Integer currentWeek,
                                     List<Map<String, String>> messages,
                                     List<String> memory) {
        int week = (currentWeek == null || currentWeek < 1) ? 1 : currentWeek;
        String draft = timetableText == null ? "" : timetableText;
        int baseVersion = timetableText == null ? 0 : timetableText.hashCode();
        List<String> steps = new ArrayList<>();
        // 跨周 move_course 需要 delete_course + add_course：delete 先应用到提案草稿，
        // 继续让模型补 add，最后合并成一个提案返回；其它首个写操作仍立即挂起。
        List<Map<String, Object>> pendingActions = new ArrayList<>();
        List<String> pendingWarnings = new ArrayList<>();
        List<Map<String, Object>> pendingConflicts = new ArrayList<>();
        boolean pendingWriteFailed = false;

        for (int step = 1; step <= MAX_LOOP_STEPS; step++) {
            Map<String, Object> parsed = chatJsonWithRetry(SYSTEM_PROMPT_LOOP,
                buildLoopUserContent(draft, week, messages, memory, steps), p -> {
                    if (p.containsKey("finish")) {
                        if (!(p.get("finish") instanceof Map)) {
                            throw new IllegalArgumentException("finish 必须是对象");
                        }
                        return;
                    }
                    if (!(p.get("tool") instanceof String)) {
                        throw new IllegalArgumentException("缺少 tool");
                    }
                    if (!(p.get("args") instanceof Map)) {
                        throw new IllegalArgumentException("缺少 args");
                    }
                    String tool = String.valueOf(p.get("tool"));
                    if (!ALLOWED_LOOP_TOOLS.contains(tool)) {
                        throw new IllegalArgumentException("未知工具：" + tool);
                    }
                });
            log.debug("agent loop step {} 输出: {}", step, parsed);

            Object finish = parsed.get("finish");
            if (finish instanceof Map<?, ?> f) {
                Object replyObj = f.get("reply");
                String reply = replyObj == null ? "" : String.valueOf(replyObj);
                List<String> updates = toStringList(f.get("memory"));
                if (!pendingActions.isEmpty()) {
                    if (pendingWriteFailed) {
                        // 跨周 delete 成功但后续 add 失败：不要返回只有 delete 的半截提案。
                        return loopResult("未能完整执行跨周调整，课表未修改，请确认后重试。",
                            false, null, List.of(), pendingWarnings, pendingConflicts,
                            steps, baseVersion, updates);
                    }
                    return loopResult(reply, true, draft, new ArrayList<>(pendingActions),
                        new ArrayList<>(pendingWarnings), new ArrayList<>(pendingConflicts),
                        steps, baseVersion, updates);
                }
                return loopResult(reply, false, null, List.of(), List.of(), List.of(),
                    steps, baseVersion, updates);
            }

            String tool = str(parsed.get("tool"));
            Map<String, Object> args = asMap(parsed.get("args"));
            if (tool == null || args == null) {
                throw new IllegalArgumentException("循环输出缺少 tool/args");
            }
            switch (tool) {
                case "query" -> steps.add("query → " + queryObservation(draft, args));
                case "move_course", "delete_course", "add_course" -> {
                    Map<String, Object> action = new LinkedHashMap<>(args);
                    action.put("type", tool);
                    ApplyResult result = applyActions(draft, week, List.of(action));
                    if (result.changed()) {
                        if (!pendingActions.isEmpty()) {
                            // 跨周第二段 add：与已挂起的 delete 合并成一个提案。
                            pendingActions.add(action);
                            pendingWarnings.addAll(result.warnings());
                            pendingConflicts.addAll(result.conflicts());
                            pendingWriteFailed = false;
                            steps.add(tool + " → 已应用");
                            return loopResult("已生成课表调整方案，请确认",
                                true, result.text(), new ArrayList<>(pendingActions),
                                new ArrayList<>(pendingWarnings), new ArrayList<>(pendingConflicts),
                                steps, baseVersion, List.of());
                        }
                        if ("delete_course".equals(tool)) {
                            // 删除先不返回：跨周还需模型补 add_course；若模型直接 finish，也会把 delete 作为提案返回。
                            pendingActions.add(action);
                            pendingWarnings.addAll(result.warnings());
                            pendingConflicts.addAll(result.conflicts());
                            draft = result.text();
                            steps.add(tool + " → 已应用，继续 add_course 或 finish");
                            continue;
                        }
                        // 首个 move/add 写变更仍立即挂起为提案，等待用户确认
                        return loopResult("已生成课表调整方案，请确认",
                            true, result.text(), List.of(action),
                            result.warnings(), result.conflicts(), steps, baseVersion,
                            List.of());
                    }
                    if (!pendingActions.isEmpty()) {
                        pendingWriteFailed = true;
                    }
                    String obs = "未执行";
                    if (!result.warnings().isEmpty()) {
                        obs += "：" + String.join("；", result.warnings());
                    }
                    steps.add(tool + " → " + obs);
                }
                default -> throw new IllegalArgumentException("未知工具：" + tool);
            }
        }
        if (!pendingActions.isEmpty()) {
            if (pendingWriteFailed) {
                return loopResult("未能完整执行跨周调整，课表未修改，请确认后重试。",
                    false, null, List.of(), pendingWarnings, pendingConflicts,
                    steps, baseVersion, List.of());
            }
            return loopResult("工具循环达到最大步数，已保留当前提案，请确认。",
                true, draft, new ArrayList<>(pendingActions),
                new ArrayList<>(pendingWarnings), new ArrayList<>(pendingConflicts),
                steps, baseVersion, List.of());
        }
        throw new IllegalStateException("工具循环达到最大步数 " + MAX_LOOP_STEPS);
    }

    private Map<String, Object> loopResult(String reply, boolean changed, String newText,
                                           List<Map<String, Object>> actions,
                                           List<String> warnings,
                                           List<Map<String, Object>> conflicts,
                                           List<String> steps,
                                           int baseVersion,
                                           List<String> memoryUpdates) {
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("code", 0);
        resp.put("baseVersion", baseVersion);
        // 诊断字段：catalog = 循环模式（prompt 只有目录，明细靠 query 工具）
        resp.put("promptMode", "catalog");
        resp.put("reply", reply);
        resp.put("actions", actions);
        resp.put("memoryUpdates", memoryUpdates);
        resp.put("changed", changed);
        resp.put("warnings", warnings);
        resp.put("conflicts", conflicts);
        resp.put("mode", "loop");
        resp.put("steps", steps);
        if (changed) {
            resp.put("newTimetableText", newText);
        }
        return resp;
    }

    /**
     * 循环版上下文：只给"目录摘要"，不塞完整课表。
     * 模型需要明细时调用 query 工具，结果作为 observation 回灌——这才是 ReAct 的"查"。
     */
    private String buildLoopUserContent(String text, int week,
                                        List<Map<String, String>> messages,
                                        List<String> memory,
                                        List<String> steps) {
        StringBuilder sb = new StringBuilder();
        sb.append("当前第").append(week).append("周。\n");
        sb.append("当前时间：").append(nowText()).append("（Asia/Shanghai）\n");
        sb.append("课表目录（仅摘要，完整明细需用 query 查询）：\n");
        sb.append(summarizeCatalog(text)).append("\n\n");

        appendMemory(sb, memory);

        if (messages != null && !messages.isEmpty()) {
            sb.append("对话：\n");
            int from = Math.max(0, messages.size() - 7);
            for (int i = from; i < messages.size(); i++) {
                Map<String, String> m = messages.get(i);
                sb.append("user".equals(m.get("role")) ? "用户: " : "助手: ")
                    .append(m.get("content")).append("\n");
            }
            sb.append("\n");
        }

        sb.append("【工具循环】\n");
        if (steps.isEmpty()) {
            sb.append("尚未执行任何步骤。请输出下一步："
                + "{\"tool\":\"...\",\"args\":{...}} 或 {\"finish\":{\"reply\":\"...\"}}");
        } else {
            sb.append("已执行步骤与 observation：\n");
            for (String s : steps) {
                sb.append("- ").append(s).append("\n");
            }
            sb.append("请决定下一步：继续调用工具，或用 finish 回复用户。");
        }
        return sb.toString();
    }

    /** 目录摘要：条数、每天几条、去重后的课程名（足够模型决定"查什么"） */
    private String summarizeCatalog(String text) {
        List<Course> courses = parse(text);
        if (courses.isEmpty()) {
            return "课表为空";
        }
        TreeSet<String> names = new TreeSet<>();
        int[] perDay = new int[8];
        for (Course c : courses) {
            names.add(c.name());
            if (c.day() >= 1 && c.day() <= 7) {
                perDay[c.day()]++;
            }
        }
        StringBuilder sb = new StringBuilder();
        sb.append("共").append(courses.size()).append("条；每天：");
        for (int d = 1; d <= 7; d++) {
            if (perDay[d] > 0) {
                sb.append("周").append(DAY_NAMES[d]).append("×").append(perDay[d]).append(" ");
            }
        }
        sb.append("；课程名：").append(String.join("、", names));
        return sb.toString();
    }

    /** 查询工具：按天 / 课程名 / 周次 / 全部，返回匹配的课表明细 */
    private String queryObservation(String text, Map<String, Object> args) {
        List<Course> courses = parse(text);
        if (courses.isEmpty()) {
            return "课表为空";
        }
        String scope = str(args.get("scope"));
        if (scope == null) {
            if (args.get("day") != null) {
                scope = "day";
            } else if (args.get("courseName") != null) {
                scope = "course";
            } else if (args.get("week") != null) {
                scope = "week";
            } else {
                scope = "all";
            }
        }

        List<Course> matched = new ArrayList<>();
        switch (scope) {
            case "day" -> {
                Integer day = intOrNull(args.get("day"));
                if (day == null) {
                    return "query 缺少 day";
                }
                for (Course c : courses) {
                    if (c.day() == day) {
                        matched.add(c);
                    }
                }
            }
            case "course" -> {
                String name = str(args.get("courseName"));
                if (name == null) {
                    return "query 缺少 courseName";
                }
                for (Course c : courses) {
                    if (c.name().contains(name) || name.contains(c.name())) {
                        matched.add(c);
                    }
                }
            }
            case "week" -> {
                Integer week = intOrNull(args.get("week"));
                if (week == null) {
                    return "query 缺少 week";
                }
                for (Course c : courses) {
                    if (week >= c.startWeek() && week <= c.endWeek()) {
                        matched.add(c);
                    }
                }
            }
            case "all" -> matched.addAll(courses);
            default -> {
                return "query 的 scope 只支持 day/course/week/all";
            }
        }

        if (matched.isEmpty()) {
            return "没有匹配的课程（scope=" + scope + "）";
        }
        List<String> lines = new ArrayList<>();
        for (Course c : matched) {
            if (lines.size() >= 40) {
                lines.add("……（还有更多，请缩小查询范围）");
                break;
            }
            lines.add(c.toLine());
        }
        return "命中" + matched.size() + "条：" + String.join("；", lines);
    }

    private Map<String, Object> asMap(Object o) {
        if (o instanceof Map<?, ?> m) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : m.entrySet()) {
                out.put(String.valueOf(e.getKey()), e.getValue());
            }
            return out;
        }
        return null;
    }

    /** 解析模型返回的 memory 数组（最多 5 条，每条 ≤100 字） */
    private List<String> toStringList(Object o) {
        List<String> out = new ArrayList<>();
        if (o instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof String s && !s.isBlank()) {
                    String t = s.trim();
                    if (t.length() > 100) {
                        t = t.substring(0, 100);
                    }
                    out.add(t);
                    if (out.size() >= 5) {
                        break;
                    }
                }
            }
        }
        return out;
    }

    /** 把用户长期记忆拼进 prompt（最多 20 条，每条 ≤100 字） */
    private void appendMemory(StringBuilder sb, List<String> memory) {
        if (memory == null || memory.isEmpty()) {
            return;
        }
        sb.append("用户长期记忆（永久，可能过时，仅作参考）：\n");
        int count = 0;
        for (String m : memory) {
            if (m == null || m.isBlank()) {
                continue;
            }
            String t = m.trim();
            if (t.length() > 100) {
                t = t.substring(0, 100);
            }
            sb.append("- ").append(t).append("\n");
            if (++count >= 20) {
                break;
            }
        }
        sb.append("\n");
    }

    // ---------- 动作执行（纯逻辑，可单测） ----------

    ApplyResult applyActions(String text, int currentWeek, List<Map<String, Object>> actions) {
        List<Course> courses = parse(text);
        List<String> warnings = new ArrayList<>();
        List<Map<String, Object>> conflicts = new ArrayList<>();
        boolean changed = false;
        for (Map<String, Object> a : actions) {
            switch (String.valueOf(a.get("type"))) {
                case "move_course" -> changed |= moveCourse(courses, a, warnings, conflicts);
                case "delete_course" -> changed |= deleteCourse(courses, a, currentWeek, warnings);
                case "add_course" -> changed |= addCourse(courses, a, currentWeek, warnings, conflicts);
                default -> { }
            }
        }
        if (changed) {
            warnOverlaps(courses, warnings);
        }
        String out = changed ? serialize(courses) : text;
        return new ApplyResult(changed, out, warnings, conflicts);
    }


    private boolean moveCourse(List<Course> courses, Map<String, Object> a,
                               List<String> warnings, List<Map<String, Object>> conflictsOut) {
        String name = str(a.get("courseName"));
        Integer fromDay = intOrNull(a.get("fromDay"));
        // 同一门课同一天可能有多次：用源节次精确定位要移动的那一节
        Integer fromStart = intOrNull(a.get("fromStartSection"));
        Integer fromEnd = intOrNull(a.get("fromEndSection"));
        Integer toDay = intOrNull(a.get("toDay"));
        Integer toStart = intOrNull(a.get("toStartSection"));
        Integer toEnd = intOrNull(a.get("toEndSection"));
        List<Integer> weeks = intList(a.get("weeks"));
        String onConflict = str(a.getOrDefault("onConflict", "block"));

        if (name == null || toDay == null || toStart == null) {
            warnings.add("移动动作缺少课程名或目标位置，已跳过");
            return false;
        }
        List<Course> sources = new ArrayList<>();
        for (Course c : courses) {
            if (isSameSource(c, name, fromDay, fromStart, fromEnd)) {
                sources.add(c);
            }
        }
        if (sources.isEmpty()) {
            warnings.add("课表中找不到指定节次的课程：" + name
                + "（若同一天有多次，请给出 fromStartSection/fromEndSection）");
            return false;
        }
        if (sources.size() > 1) {
            warnings.add("同名课程匹配到多节，未执行；请指定 fromStartSection/fromEndSection");
            return false;
        }
        Course first = sources.get(0);
        int end = toEnd != null ? toEnd : toStart + (first.endSection() - first.startSection());
        if (!validDay(toDay) || !validSection(toStart) || !validSection(end) || end < toStart) {
            warnings.add("目标位置不合法（星期 1-7，节次 1-13）");
            return false;
        }

        if (weeks == null || weeks.isEmpty()) {
            // 整门课移动：检查它所占的每一周的目标时段
            TreeSet<Integer> allWeeks = new TreeSet<>();
            for (Course c : sources) {
                for (int w = c.startWeek(); w <= c.endWeek(); w++) {
                    allWeeks.add(w);
                }
            }
            if (!resolveConflicts(courses, name, fromDay, toDay, toStart, end, allWeeks,
                    onConflict, warnings, conflictsOut)) {
                return false;
            }
            for (int i = 0; i < courses.size(); i++) {
                Course c = courses.get(i);
                if (isSameSource(c, name, fromDay, fromStart, fromEnd)) {
                    courses.set(i, new Course(toDay, c.name(), c.teacher(), toStart, end,
                        c.location(), c.startWeek(), c.endWeek()));
                }
            }
            return true;
        }

        // 指定周次移動：逐周冲突处理
        TreeSet<Integer> moveWeeks = new TreeSet<>();
        for (int w : weeks) {
            if (w >= 1 && w <= 30) {
                moveWeeks.add(w);
            }
        }
        if (moveWeeks.isEmpty()) {
            warnings.add("周次列表不合法");
            return false;
        }
        if (!resolveConflicts(courses, name, fromDay, toDay, toStart, end, moveWeeks,
                onConflict, warnings, conflictsOut)) {
            return false;
        }

        List<Course> result = new ArrayList<>();
        boolean moved = false;
        for (Course c : courses) {
            boolean isSource = isSameSource(c, name, fromDay, fromStart, fromEnd);
            if (!isSource) {
                result.add(c);
                continue;
            }
            TreeSet<Integer> toMove = new TreeSet<>();
            TreeSet<Integer> keep = new TreeSet<>();
            for (int w = c.startWeek(); w <= c.endWeek(); w++) {
                if (moveWeeks.contains(w)) {
                    toMove.add(w);
                } else {
                    keep.add(w);
                }
            }
            for (int[] r : ranges(keep)) {
                result.add(new Course(c.day(), c.name(), c.teacher(), c.startSection(),
                    c.endSection(), c.location(), r[0], r[1]));
            }
            for (int[] r : ranges(toMove)) {
                result.add(new Course(toDay, c.name(), c.teacher(), toStart, end,
                    c.location(), r[0], r[1]));
                moved = true;
            }
        }
        if (!moved) {
            warnings.add("该课程不包含指定周次");
            return false;
        }
        courses.clear();
        courses.addAll(result);
        return true;
    }

    private boolean deleteCourse(List<Course> courses, Map<String, Object> a,
                                 int currentWeek, List<String> warnings) {
        String name = str(a.get("courseName"));
        Integer day = intOrNull(a.get("day"));
        Integer startSec = intOrNull(a.get("startSection"));
        Integer endSec = intOrNull(a.get("endSection"));
        List<Integer> weeks = intList(a.get("weeks"));
        if (name == null) {
            warnings.add("删除动作缺少课程名");
            return false;
        }
        List<Course> result = new ArrayList<>();
        boolean changed = false;
        for (Course c : courses) {
            boolean isTarget = c.name().equals(name)
                && (day == null || c.day() == day)
                && (startSec == null || c.startSection() == startSec)
                && (endSec == null || c.endSection() == endSec);
            if (!isTarget) {
                result.add(c);
                continue;
            }
            if (weeks == null || weeks.isEmpty()) {
                changed = true; // 整门删除
                continue;
            }
            TreeSet<Integer> keep = new TreeSet<>();
            int total = c.endWeek() - c.startWeek() + 1;
            for (int w = c.startWeek(); w <= c.endWeek(); w++) {
                if (!weeks.contains(w)) {
                    keep.add(w);
                }
            }
            if (keep.size() != total) {
                changed = true;
            }
            for (int[] r : ranges(keep)) {
                result.add(new Course(c.day(), c.name(), c.teacher(), c.startSection(),
                    c.endSection(), c.location(), r[0], r[1]));
            }
        }
        if (!changed) {
            warnings.add("没有找到要删除的课程：" + name);
            return false;
        }
        courses.clear();
        courses.addAll(result);
        return true;
    }

    private boolean addCourse(List<Course> courses, Map<String, Object> a,
                              int currentWeek, List<String> warnings,
                              List<Map<String, Object>> conflictsOut) {
        String name = str(a.get("courseName"));
        String teacher = str(a.get("teacher"));
        String location = str(a.get("location"));
        Integer day = intOrNull(a.get("day"));
        Integer start = intOrNull(a.get("startSection"));
        Integer end = intOrNull(a.get("endSection"));
        List<Integer> weeks = intList(a.get("weeks"));
        String onConflict = str(a.getOrDefault("onConflict", "block"));
        if (name == null || day == null || start == null) {
            warnings.add("新增动作缺少课程名/星期/节次");
            return false;
        }
        if (end == null) {
            end = start;
        }
        if (!validDay(day) || !validSection(start) || !validSection(end) || end < start) {
            warnings.add("新增课程的星期或节次不合法");
            return false;
        }
        TreeSet<Integer> weekSet = new TreeSet<>();
        if (weeks == null || weeks.isEmpty()) {
            weekSet.add(currentWeek);
        } else {
            for (int w : weeks) {
                if (w >= 1 && w <= 30) {
                    weekSet.add(w);
                }
            }
        }
        if (weekSet.isEmpty()) {
            warnings.add("新增课程的周次不合法");
            return false;
        }
        if (!resolveConflicts(courses, null, null, day, start, end, weekSet,
                onConflict, warnings, conflictsOut)) {
            return false;
        }
        for (int[] r : ranges(weekSet)) {
            courses.add(new Course(day, name, teacher == null || teacher.isBlank() ? "-" : teacher,
                start, end, location == null || location.isBlank() ? "-" : location, r[0], r[1]));
        }
        return true;
    }

    /**
     * 目标时段冲突处理：
     * block（默认）→ 收集冲突并中止；replace → 删除冲突课程对应周次后继续；
     * coexist → 允许重叠继续（前端并排显示）。返回 false 表示中止本次动作。
     */
    private boolean resolveConflicts(List<Course> courses, String skipName, Integer skipDay,
                                     int day, int startSec, int endSec, Set<Integer> weeks,
                                     String onConflict, List<String> warnings,
                                     List<Map<String, Object>> conflictsOut) {
        List<Map<String, Object>> found = new ArrayList<>();
        for (int w : weeks) {
            found.addAll(conflictsFor(courses, skipName, skipDay, day, startSec, endSec, w));
        }
        if (found.isEmpty()) {
            return true;
        }
        conflictsOut.addAll(found);

        if ("replace".equals(onConflict)) {
            for (Map<String, Object> c : found) {
                removeWeekAt(courses, day, startSec, endSec, ((Number) c.get("week")).intValue());
            }
            warnings.add("已删除目标时段上冲突的课程（按周拆分，其余周保留）");
            return true;
        }
        if ("coexist".equals(onConflict)) {
            warnings.add("目标时段与已有课程重叠，按并存处理（前端需并排显示）");
            return true;
        }
        for (Map<String, Object> c : found) {
            warnings.add("第" + c.get("week") + "周 周" + DAY_NAMES[day] + " 第"
                + c.get("startSection") + "-" + c.get("endSection")
                + "节 已被《" + c.get("occupiedBy")
                + "》占用，未执行；可选 replace（删除原课）或 coexist（并存显示）");
        }
        return false;
    }

    private List<Map<String, Object>> conflictsFor(List<Course> courses, String skipName,
                                                   Integer skipDay, int day,
                                                   int startSec, int endSec, int week) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Course c : courses) {
            if (skipName != null && c.name().equals(skipName)
                && (skipDay == null || c.day() == skipDay)) {
                continue;
            }
            if (c.day() != day || week < c.startWeek() || week > c.endWeek()) {
                continue;
            }
            if (endSec < c.startSection() || startSec > c.endSection()) {
                continue;
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("week", week);
            m.put("day", day);
            m.put("startSection", c.startSection());
            m.put("endSection", c.endSection());
            m.put("occupiedBy", c.name());
            out.add(m);
        }
        return out;
    }

    /** 删除"某天/某节次/某一周"上的课程（按周拆分，保留其他周） */
    private void removeWeekAt(List<Course> courses, int day, int startSec, int endSec, int week) {
        List<Course> rebuilt = new ArrayList<>();
        for (Course c : courses) {
            boolean hit = c.day() == day
                && !(endSec < c.startSection() || startSec > c.endSection())
                && week >= c.startWeek() && week <= c.endWeek();
            if (!hit) {
                rebuilt.add(c);
                continue;
            }
            TreeSet<Integer> keep = new TreeSet<>();
            for (int w = c.startWeek(); w <= c.endWeek(); w++) {
                if (w != week) {
                    keep.add(w);
                }
            }
            for (int[] r : ranges(keep)) {
                rebuilt.add(new Course(c.day(), c.name(), c.teacher(), c.startSection(),
                    c.endSection(), c.location(), r[0], r[1]));
            }
        }
        courses.clear();
        courses.addAll(rebuilt);
    }

    /** 同一周内不同课程时间重叠时提醒（前端并排显示） */
    private void warnOverlaps(List<Course> courses, List<String> warnings) {
        Set<String> reported = new TreeSet<>();
        for (int i = 0; i < courses.size(); i++) {
            Course a = courses.get(i);
            for (int j = i + 1; j < courses.size(); j++) {
                Course b = courses.get(j);
                if (a.day() != b.day()) {
                    continue;
                }
                if (a.endSection() < b.startSection() || a.startSection() > b.endSection()) {
                    continue;
                }
                int from = Math.max(a.startWeek(), b.startWeek());
                int to = Math.min(a.endWeek(), b.endWeek());
                if (from > to) {
                    continue;
                }
                String key = from + "-" + to + "|" + a.day() + "|" + a.name() + "|" + b.name();
                if (reported.add(key)) {
                    warnings.add("第" + from + (to > from ? "-" + to : "") + "周 周"
                        + DAY_NAMES[a.day()] + " 第"
                        + Math.min(a.startSection(), b.startSection())
                        + "节起 有课程重叠：《" + a.name() + "》《" + b.name()
                        + "》（前端将并排显示）");
                }
            }
        }
    }

    // ---------- 解析 / 序列化 / 工具 ----------

    private List<Course> parse(String text) {
        List<Course> list = new ArrayList<>();
        for (String line : text.split("\n")) {
            String t = line.trim();
            if (t.isEmpty()) {
                continue;
            }
            Matcher m = LINE.matcher(t);
            if (!m.matches()) {
                throw new IllegalArgumentException("课表行格式无法识别：" + t);
            }
            int ss = Integer.parseInt(m.group(4));
            int es = m.group(5) == null ? ss : Integer.parseInt(m.group(5));
            int sw = Integer.parseInt(m.group(7));
            int ew = m.group(8) == null ? sw : Integer.parseInt(m.group(8));
            Integer day = DAY_INDEX.get(m.group(1));
            if (day == null) {
                throw new IllegalArgumentException("无法识别的星期：" + t);
            }
            list.add(new Course(day, m.group(2), m.group(3), ss, es, m.group(6), sw, ew));
        }
        return list;
    }

    private String serialize(List<Course> courses) {
        List<String> lines = new ArrayList<>();
        for (Course c : courses) {
            lines.add(c.toLine());
        }
        return String.join("\n", lines);
    }

    private List<int[]> ranges(TreeSet<Integer> weeks) {
        List<int[]> out = new ArrayList<>();
        Integer start = null;
        Integer prev = null;
        for (int w : weeks) {
            if (start == null) {
                start = w;
            } else if (w != prev + 1) {
                out.add(new int[]{start, prev});
                start = w;
            }
            prev = w;
        }
        if (start != null) {
            out.add(new int[]{start, prev});
        }
        return out;
    }

    private boolean validDay(int d) {
        return d >= 1 && d <= 7;
    }

    private boolean validSection(int s) {
        return s >= 1 && s <= 13;
    }

    /** 是否是本次动作的“源课程”：课程名 + 星期 +（可选）节次精确匹配 */
    private boolean isSameSource(Course c, String name, Integer fromDay,
                                 Integer fromStart, Integer fromEnd) {
        return c.name().equals(name)
            && (fromDay == null || c.day() == fromDay)
            && (fromStart == null || c.startSection() == fromStart)
            && (fromEnd == null || c.endSection() == fromEnd);
    }

    private String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private Integer intOrNull(Object o) {
        if (o instanceof Number n) {
            return n.intValue();
        }
        if (o instanceof String s) {
            String t = s.trim();
            if (t.matches("\\d+")) {
                return Integer.parseInt(t);
            }
            // 容错：模型可能输出"周三""星期四""周天"
            String day = t.replace("星期", "").replace("周", "");
            if (day.length() == 1) {
                int idx = "一二三四五六日天".indexOf(day.charAt(0));
                if (idx >= 0) {
                    return idx == 7 ? 7 : idx + 1; // 天→7，日→7
                }
            }
        }
        return null;
    }

    private List<Integer> intList(Object o) {
        List<Integer> out = new ArrayList<>();
        if (o instanceof List<?> l) {
            for (Object item : l) {
                Integer v = intOrNull(item);
                if (v != null) {
                    out.add(v);
                }
            }
            return out;
        }
        // 容错：模型可能输出 "10-13周" / "10,12" 这类字符串
        if (o instanceof String s) {
            for (String token : s.split("[,，、\\s]+")) {
                String t = token.replaceAll("周$", "").trim();
                if (t.matches("\\d+")) {
                    int v = Integer.parseInt(t);
                    if (v >= 1 && v <= 30) {
                        out.add(v);
                    }
                } else if (t.matches("\\d+-\\d+")) {
                    String[] parts = t.split("-");
                    int from = Integer.parseInt(parts[0]);
                    int to = Integer.parseInt(parts[1]);
                    for (int w = from; w <= to && w <= 30; w++) {
                        if (w >= 1) {
                            out.add(w);
                        }
                    }
                }
            }
        }
        return out;
    }

    // ---------- LLM 输入 / 输出处理 ----------

    private String buildUserContent(String text, int week, List<Map<String, String>> messages) {
        return buildUserContent(text, week, messages, List.of());
    }

    private String buildUserContent(String text, int week,
                                    List<Map<String, String>> messages,
                                    List<String> memory) {
        StringBuilder sb = new StringBuilder();
        sb.append("当前第").append(week).append("周。\n");
        sb.append("当前时间：").append(nowText()).append("（Asia/Shanghai）\n");
        sb.append("当前课表：\n");
        sb.append(text == null || text.isBlank() ? "（空）" : text).append("\n\n");
        appendMemory(sb, memory);
        if (messages != null && messages.size() > 1) {
            sb.append("最近对话：\n");
            int from = Math.max(0, messages.size() - 7);
            for (int i = from; i < messages.size() - 1; i++) {
                Map<String, String> m = messages.get(i);
                sb.append("user".equals(m.get("role")) ? "用户: " : "助手: ")
                    .append(m.get("content")).append("\n");
            }
            sb.append("\n");
        }
        if (messages != null && !messages.isEmpty()) {
            sb.append("用户最新指令：").append(messages.get(messages.size() - 1).get("content"));
        }
        return sb.toString();
    }

    /**
     * JSON 模式调用 + 结构校验；不合法时带错误反馈重试一次，仍失败则抛异常。
     * 注意：DeepSeek json_object 只保证语法，字段/枚举仍需这里校验。
     */
    private Map<String, Object> chatJsonWithRetry(String systemPrompt, String userContent,
                                                  Consumer<Map<String, Object>> validator) {
        String feedback = "";
        Exception last = null;
        for (int attempt = 1; attempt <= 2; attempt++) {
            String raw = llmClient.chatJson(systemPrompt, userContent + feedback);
            try {
                Map<String, Object> parsed = parseModelJson(raw);
                validator.accept(parsed);
                return parsed;
            } catch (Exception e) {
                last = e;
                log.warn("模型输出不合法（第 {} 次）：{}", attempt, e.getMessage());
                if (attempt < 2) {
                    LlmCallRecorder.recordRetry();
                }
                feedback = "\n\n上一次输出不符合要求：" + e.getMessage()
                    + "。请只输出合法 JSON。";
            }
        }
        throw new IllegalArgumentException("模型连续输出不合法 JSON："
            + (last == null ? "" : last.getMessage()), last);
    }

    private Map<String, Object> parseModelJson(String raw) {
        String s = raw.trim();
        if (s.startsWith("```")) {
            int nl = s.indexOf('\n');
            if (nl > 0) {
                s = s.substring(nl + 1);
            }
            int fence = s.lastIndexOf("```");
            if (fence >= 0) {
                s = s.substring(0, fence);
            }
            s = s.trim();
        }
        try {
            ObjectMapper mapper = new ObjectMapper();
            return mapper.readValue(s, Map.class);
        } catch (Exception e) {
            throw new IllegalArgumentException("模型返回的不是有效 JSON：" + raw, e);
        }
    }

    private List<Map<String, Object>> normalizeActions(Object o) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (o instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> m) {
                    Map<String, Object> mm = new LinkedHashMap<>();
                    for (Map.Entry<?, ?> e : m.entrySet()) {
                        mm.put(String.valueOf(e.getKey()), e.getValue());
                    }
                    if (ALLOWED_ACTIONS.contains(String.valueOf(mm.get("type")))) {
                        out.add(mm);
                    }
                }
            }
        }
        return out;
    }

    private static final String SYSTEM_PROMPT = """
        你是课表调整助手。用户用自然语言提出调课、删课、加课或查询需求。
        课表每行格式：周X 课程名 老师 A-B节 教室 C-D周（单节写作 A节，单周写作 C周）。

        只输出一个 JSON 对象，不要 markdown 代码块，不要任何解释：
        {"reply":"给用户的中文说明","actions":[...],"memory":["长期信息"]}

        允许的动作：
        1. move_course：
        {"type":"move_course","courseName":"课程名","fromDay":5,"toDay":1,"fromStartSection":3,"fromEndSection":4,"toStartSection":1,"toEndSection":2,"weeks":[12],"onConflict":"block"}
        - 只用于【同一周内】调整星期/节次；跨周（如"这周→下周"）请改用 delete_course + add_course
        - fromDay 可选（1-7，1=周一）；weeks 省略=整门课移动；weeks=[12] 表示只调整第 12 周
        - "这周"用输入中的当前周数字；"下周"=当前周+1
        - 周次语义先分清：
          · 用户明确说"这周/本周某天…，下周某天…"=跨周调整，直接 delete_course + add_course，不要追问"只改本周还是整门课"
          · 只说"这周三/本周三"且没说明"只改这一次"也没说下周：可能是本周一次，也可能整门课；actions 留空，reply 追问"只改本周一次，还是整门课/每周？"
            例如"这周三早八的大学英语挪到周五早八"没有"只改本周/只改第X周"，也必须先追问，不能直接按当前周 move
          · 用户说"这周的某门课改到周X"且上下文明显是本周：按当前周执行，不要额外追问
          · 只说"周三/周五"没带"这周/本周"：沿用 weeks 省略=整门课，不要额外追问
        2. delete_course：
        {"type":"delete_course","courseName":"课程名","day":5,"startSection":6,"endSection":7,"weeks":[12]}
        - day/weeks 省略 = 整门课删除；同一天同一门课有多次时，用 startSection/endSection 指明删哪一节
        3. add_course：
        {"type":"add_course","courseName":"课程名","teacher":"-","location":"教室","day":1,"startSection":1,"endSection":2,"weeks":[12],"onConflict":"block"}
        4. query：actions 输出空数组，回答写在 reply。

        冲突处理（onConflict）：
        - "block"（默认）：目标时段已被占用时不执行，服务端会返回 conflicts；
          此时 reply 要明确告诉用户被哪门课占用，并询问：删除原课、并存显示、还是取消
        - "replace"：先删除目标时段冲突的课程（按周拆分），再执行本次动作
        - "coexist"：允许两门课重叠（前端并排显示）
        - 默认必须是 block；用户没有明确同意"替换/并存"时，不要主动用 replace/coexist
        - 如果对话历史显示用户已选择"删掉/并存"，请设置对应的 onConflict 后重试动作

        规则：
        - 只能使用上述四类动作；
        - 星期 1-7、节次 1-13、周次为数字数组；
        - 【同一门课同一天出现多次】时：move_course 必须带 fromStartSection/fromEndSection
          指明要移动的是哪一节；delete_course 用 startSection/endSection 指明。
          如果用户没说清是哪一节（例如只说"把周三的形势与政策挪走"），
          不要默认全选，actions 留空并在 reply 中追问具体节次；
        - 当用户透露稳定的长期信息（称呼、偏好、固定约束等）时，额外输出 memory 数组
          （每条≤30字、最多3条）；一次性指令不要写入；没有可省略 memory 字段；
        - 不确定时 actions 为空并在 reply 中说明缺少什么信息；
        - reply 用简洁中文。
        """;

    /** 工具循环版提示词：每步只输出一个 JSON（调用工具或 finish） */
    private static final String SYSTEM_PROMPT_LOOP = """
        你是课表调整助手，通过工具循环完成任务。
        课表每行格式：周X 课程名 老师 A-B节 教室 C-D周（单节写作 A节，单周写作 C周）。

        每一步只输出一个 JSON，二选一，不要 markdown 代码块，不要解释：
        1. 调用工具：{"tool":"query|move_course|delete_course|add_course","args":{...}}
        2. 结束并回复：{"finish":{"reply":"给用户的中文说明","memory":["长期信息"]}}

        工具参数：
        - query：{"scope":"day|course|week|all","day":3,"courseName":"形势与政策5","week":12}
          · scope=day 配合 day；scope=course 配合 courseName；
            scope=week 配合 week；scope=all 返回全部明细
        - move_course：{"courseName","fromDay","fromStartSection","fromEndSection",
          "toDay","toStartSection","toEndSection","weeks","onConflict"}
        - delete_course：{"courseName","day","startSection","endSection","weeks"}
        - add_course：{"courseName","teacher","location","day","startSection",
          "endSection","weeks","onConflict"}

        规则：
        - 你的上下文只有【课表目录摘要】，没有完整明细；
          回答查询或执行改动前，必须先调用 query 查到确切的行（节次/周次/教室），不要臆造；
        - 只用于同一周内调整时用 move_course；跨周用 delete_course + add_course；
          跨周时 delete 后必须继续调用 add_course，不要只 delete 就 finish，系统会合并成一个提案；
        - 参数类型：星期必须用数字 1-7（不要写"周三"）；周次必须用数字数组（不要写"10-13周"）；
        - "这周"=当前周，"下周"=当前周+1；
        - 周次语义先分清：
          · 用户明确说"这周/本周某天…，下周某天…"=跨周调整，直接 delete_course + add_course，不要追问"只改本周还是整门课"
          · 只说"这周三/本周三"且没说明"只改这一次"也没说下周：可能是本周一次，也可能整门课；用 finish 追问"只改本周一次，还是整门课/每周？"，不要调用写工具
            例如"这周三早八的大学英语挪到周五早八"没有"只改本周/只改第X周"，也必须先追问，不能直接按当前周 move
          · 用户说"这周的某门课改到周X"且上下文明显是本周：按当前周执行，不要额外追问
          · 只说"周三/周五"没带"这周/本周"：沿用 weeks 省略=整门课，不要额外追问
        - 同一门课同一天出现多次时，必须用 fromStartSection/fromEndSection
          （删除用 startSection/endSection）指明具体哪一节；不确定就 finish 追问；
        - onConflict 默认 block；用户没有明确同意"替换/并存"时，不要主动用 replace/coexist；
        - 写操作若返回"未执行/冲突"，根据 observation 决定：追问用户，
          或改用 onConflict=replace/coexist 重试（只有用户已明确选择时）；
        - 写操作会先变成提案，由用户确认后生效，你无需重复确认；
        - 当用户透露稳定的长期信息（称呼、偏好、固定约束等）时，在 finish 里额外输出
          memory 数组（每条≤30字、最多3条）；一次性指令不要写入；没有可省略；
        - 回答用简洁中文。
        """;
}
