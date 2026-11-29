package com.example.weather_server.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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

    private final LlmClient llmClient;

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

    record ApplyResult(boolean changed, String text, List<String> warnings) {}

    public Map<String, Object> chat(String timetableText, Integer currentWeek,
                                    List<Map<String, String>> messages) {
        int week = (currentWeek == null || currentWeek < 1) ? 1 : currentWeek;
        String raw = llmClient.chat(SYSTEM_PROMPT, buildUserContent(timetableText, week, messages));
        Map<String, Object> parsed = parseModelJson(raw);

        String reply = String.valueOf(parsed.getOrDefault("reply", ""));
        List<Map<String, Object>> actions = normalizeActions(parsed.get("actions"));

        ApplyResult result;
        try {
            result = applyActions(timetableText == null ? "" : timetableText, week, actions);
        } catch (IllegalArgumentException e) {
            result = new ApplyResult(false, timetableText == null ? "" : timetableText,
                List.of(e.getMessage()));
        }

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("code", 0);
        resp.put("reply", reply);
        resp.put("actions", actions);
        resp.put("changed", result.changed());
        resp.put("warnings", result.warnings());
        if (result.changed()) {
            resp.put("newTimetableText", result.text());
        }
        return resp;
    }

    // ---------- 动作执行（纯逻辑，可单测） ----------

    ApplyResult applyActions(String text, int currentWeek, List<Map<String, Object>> actions) {
        List<Course> courses = parse(text);
        List<String> warnings = new ArrayList<>();
        boolean changed = false;
        for (Map<String, Object> a : actions) {
            switch (String.valueOf(a.get("type"))) {
                case "move_course" -> changed |= moveCourse(courses, a, warnings);
                case "delete_course" -> changed |= deleteCourse(courses, a, currentWeek, warnings);
                case "add_course" -> changed |= addCourse(courses, a, currentWeek, warnings);
                default -> { }
            }
        }
        if (changed) {
            warnDuplicates(courses, warnings);
        }
        String out = changed ? serialize(courses) : text;
        return new ApplyResult(changed, out, warnings);
    }

    /** 同一周内同一门课出现多次时给出提醒（跨周移动 = 删除+新增，可能造成重复） */
    private void warnDuplicates(List<Course> courses, List<String> warnings) {
        Map<String, Integer> seen = new LinkedHashMap<>();
        Set<String> reported = new TreeSet<>();
        for (Course c : courses) {
            for (int w = c.startWeek(); w <= c.endWeek(); w++) {
                String key = c.name() + "|" + w;
                int n = seen.merge(key, 1, Integer::sum);
                if (n == 2 && reported.add(key)) {
                    warnings.add("注意：第" + w + "周内《" + c.name() + "》出现了两次，请确认是否符合预期");
                }
            }
        }
    }

    private boolean moveCourse(List<Course> courses, Map<String, Object> a, List<String> warnings) {
        String name = str(a.get("courseName"));
        Integer fromDay = intOrNull(a.get("fromDay"));
        Integer toDay = intOrNull(a.get("toDay"));
        Integer toStart = intOrNull(a.get("toStartSection"));
        Integer toEnd = intOrNull(a.get("toEndSection"));
        List<Integer> weeks = intList(a.get("weeks"));

        if (name == null || toDay == null || toStart == null) {
            warnings.add("移动动作缺少课程名或目标位置，已跳过");
            return false;
        }
        List<Course> sources = new ArrayList<>();
        for (Course c : courses) {
            if (c.name().equals(name) && (fromDay == null || c.day() == fromDay)) {
                sources.add(c);
            }
        }
        if (sources.isEmpty()) {
            warnings.add("课表中找不到课程：" + name);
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
            for (Course c : sources) {
                for (int w = c.startWeek(); w <= c.endWeek(); w++) {
                    if (conflicts(courses, name, fromDay, toDay, toStart, end, w)) {
                        warnings.add("目标时段与已有课程冲突：第" + w + "周");
                        return false;
                    }
                }
            }
            for (int i = 0; i < courses.size(); i++) {
                Course c = courses.get(i);
                if (c.name().equals(name) && (fromDay == null || c.day() == fromDay)) {
                    courses.set(i, new Course(toDay, c.name(), c.teacher(), toStart, end,
                        c.location(), c.startWeek(), c.endWeek()));
                }
            }
            return true;
        }

        // 指定周次移動：逐周冲突检查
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
        for (int w : moveWeeks) {
            if (conflicts(courses, name, fromDay, toDay, toStart, end, w)) {
                warnings.add("第" + w + "周目标时段已被占用");
                return false;
            }
        }

        List<Course> result = new ArrayList<>();
        boolean moved = false;
        for (Course c : courses) {
            boolean isSource = c.name().equals(name) && (fromDay == null || c.day() == fromDay);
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
        List<Integer> weeks = intList(a.get("weeks"));
        if (name == null) {
            warnings.add("删除动作缺少课程名");
            return false;
        }
        List<Course> result = new ArrayList<>();
        boolean changed = false;
        for (Course c : courses) {
            boolean isTarget = c.name().equals(name) && (day == null || c.day() == day);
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
                              int currentWeek, List<String> warnings) {
        String name = str(a.get("courseName"));
        String teacher = str(a.get("teacher"));
        String location = str(a.get("location"));
        Integer day = intOrNull(a.get("day"));
        Integer start = intOrNull(a.get("startSection"));
        Integer end = intOrNull(a.get("endSection"));
        List<Integer> weeks = intList(a.get("weeks"));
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
        for (int w : weekSet) {
            if (conflicts(courses, null, null, day, start, end, w)) {
                warnings.add("第" + w + "周目标时段已被占用，未新增");
                return false;
            }
        }
        for (int[] r : ranges(weekSet)) {
            courses.add(new Course(day, name, teacher == null || teacher.isBlank() ? "-" : teacher,
                start, end, location == null || location.isBlank() ? "-" : location, r[0], r[1]));
        }
        return true;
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

    private boolean conflicts(List<Course> courses, String skipName, Integer skipDay,
                              int day, int startSec, int endSec, int week) {
        for (Course c : courses) {
            if (skipName != null && c.name().equals(skipName)
                && (skipDay == null || c.day() == skipDay)) {
                continue;
            }
            if (c.day() != day) {
                continue;
            }
            if (week < c.startWeek() || week > c.endWeek()) {
                continue;
            }
            if (!(endSec < c.startSection() || startSec > c.endSection())) {
                return true;
            }
        }
        return false;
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

    private String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private Integer intOrNull(Object o) {
        if (o instanceof Number n) {
            return n.intValue();
        }
        if (o instanceof String s && s.matches("\\d+")) {
            return Integer.parseInt(s);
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
        }
        return out;
    }

    // ---------- LLM 输入 / 输出处理 ----------

    private String buildUserContent(String text, int week, List<Map<String, String>> messages) {
        StringBuilder sb = new StringBuilder();
        sb.append("当前第").append(week).append("周。\n当前课表：\n");
        sb.append(text == null || text.isBlank() ? "（空）" : text).append("\n\n");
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
        {"reply":"给用户的中文说明","actions":[...]}

        允许的动作：
        1. move_course：
        {"type":"move_course","courseName":"课程名","fromDay":5,"toDay":1,"toStartSection":1,"toEndSection":2,"weeks":[12]}
        - 只用于【同一周内】调整星期/节次；跨周（如"这周→下周"）请改用 delete_course + add_course
        - fromDay 可选（1-7，1=周一）；weeks 省略=整门课移动；weeks=[12] 表示只调整第 12 周
        - "这周"用输入中的当前周数字；"下周"=当前周+1
        2. delete_course：
        {"type":"delete_course","courseName":"课程名","day":5,"weeks":[12]}
        - day/weeks 省略 = 整门课删除
        3. add_course：
        {"type":"add_course","courseName":"课程名","teacher":"-","location":"教室","day":1,"startSection":1,"endSection":2,"weeks":[12]}
        4. query：actions 输出空数组，回答写在 reply。

        规则：
        - 只能使用上述四类动作；
        - 星期 1-7、节次 1-13、周次为数字数组；
        - 不确定时 actions 为空并在 reply 中说明缺少什么信息；
        - reply 用简洁中文。
        """;
}
