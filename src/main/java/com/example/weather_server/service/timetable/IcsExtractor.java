package com.example.weather_server.service.timetable;

import java.nio.charset.StandardCharsets;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;

/**
 * ICS 课表确定性解析（尽量 0 Token）：
 * 支持单次事件和常见的 FREQ=WEEKLY（INTERVAL=1，可选 COUNT/UNTIL/BYDAY=当天，支持 EXDATE）。
 * 不支持的 RRULE / 异常实例只给 warning，不硬猜，也不调用 LLM。
 */
@Component
public class IcsExtractor implements TimetableExtractor {

    private static final ZoneId DEFAULT_ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter BASIC_DT = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss");
    private static final DateTimeFormatter BASIC_DATE = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final int MAX_OCCURRENCES = 30;
    private static final int MAX_EVENTS = 200;
    private static final int MAX_OUTPUT_LINES = 300;
    private static final int MAX_START_DIFF_MINUTES = 30;
    private static final int MAX_END_OVERFLOW_MINUTES = 30;
    private static final String[] DAY_NAMES = {"", "周一", "周二", "周三", "周四", "周五", "周六", "周日"};
    private static final Set<String> ALLOWED_RRULE_KEYS =
        Set.of("FREQ", "INTERVAL", "COUNT", "UNTIL", "BYDAY");
    private static final Pattern TEACHER_PATTERN = Pattern.compile(
        "(?:授课教师|任课教师|教师|老师)\\s*[:：]\\s*([^\\s,，;；\\n]+)");

    @Override
    public Set<TimetableFileType> supportedTypes() {
        return Set.of(TimetableFileType.ICS);
    }

    @Override
    public ExtractedTimetable extract(TimetableFileType type, byte[] content,
                                      ImportMappingOptions options) {
        List<String> warnings = new ArrayList<>();
        List<IcsEvent> events = parseEvents(decode(content), warnings);
        if (events.isEmpty()) {
            warnings.add("ICS 里没有找到 VEVENT 事件");
            return new ExtractedTimetable(type, "", false, true, false, warnings);
        }

        boolean mappingComplete = options != null && options.isComplete();
        LocalDate semesterStart = mappingComplete ? parseDate(options.semesterStartDate()) : null;
        List<Integer> sectionStarts = mappingComplete ? parseSectionTimes(options.sectionStartTimes()) : null;
        if (mappingComplete && (semesterStart == null || sectionStarts == null)) {
            warnings.add("学期开始日期或节次时间格式无法识别，无法换算周次和节次");
            mappingComplete = false;
        }
        int duration = mappingComplete ? options.classDurationMinutes() : 0;

        List<String> unmappedLines = new ArrayList<>();
        Map<GroupKey, TreeSet<Integer>> grouped = new LinkedHashMap<>();
        boolean review = false;
        boolean unmappedWarningAdded = false;
        int processed = 0;

        for (IcsEvent ev : events) {
            if (++processed > MAX_EVENTS) {
                warnings.add("事件数量超过 " + MAX_EVENTS + "，其余事件已忽略");
                review = true;
                break;
            }
            String course = cleanToken(ev.summary);
            if ("-".equals(course)) {
                warnings.add("跳过缺少 SUMMARY 的事件");
                review = true;
                continue;
            }
            if (ev.recurrenceOverride) {
                warnings.add("包含 RECURRENCE-ID 异常实例，暂不支持，已跳过事件：" + course);
                review = true;
                continue;
            }
            if (ev.hasRdate) {
                warnings.add("RDATE 暂不支持，已忽略：" + course);
                review = true;
            }
            IcsDate start = parseIcsDate(ev.dtStart, warnings, "DTSTART");
            IcsDate end = parseIcsDate(ev.dtEnd, warnings, "DTEND");
            if (start == null || end == null) {
                warnings.add("事件缺少合法的 DTSTART/DTEND，已跳过：" + course);
                review = true;
                continue;
            }
            if (start.dateOnly() || end.dateOnly()) {
                warnings.add("全天事件无法映射到节次，已跳过：" + course);
                review = true;
                continue;
            }
            LocalDateTime startLocal = toDefaultLocal(start);
            LocalDateTime endLocal = toDefaultLocal(end);
            if (!endLocal.isAfter(startLocal)) {
                warnings.add("事件结束时间不晚于开始时间，已跳过：" + course);
                review = true;
                continue;
            }

            List<LocalDateTime> occurrences = expandOccurrences(ev, startLocal, course, warnings);
            if (occurrences == null) {
                review = true;
                continue;
            }
            if (!warnings.isEmpty()) {
                review = true;
            }

            // EXDATE 例外：按日期或日期时间排除
            Set<LocalDate> exDates = new HashSet<>();
            Set<LocalDateTime> exDateTimes = new HashSet<>();
            for (RawDateValue raw : ev.exDates) {
                for (String token : raw.value().split(",")) {
                    String t = token.trim();
                    if (t.isEmpty()) {
                        continue;
                    }
                    IcsDate ex = parseIcsDate(new RawDateValue(t, raw.params()), warnings, "EXDATE");
                    if (ex == null) {
                        warnings.add("无法解析 EXDATE：" + t);
                        continue;
                    }
                    if (ex.dateOnly()) {
                        exDates.add(ex.local().toLocalDate());
                    } else {
                        exDateTimes.add(toDefaultLocal(ex));
                    }
                }
            }

            String teacher = extractTeacher(ev.description);
            String location = cleanToken(ev.location);

            for (LocalDateTime occ : occurrences) {
                if (exDates.contains(occ.toLocalDate()) || exDateTimes.contains(occ)) {
                    continue;
                }
                if (!mappingComplete) {
                    if (!unmappedWarningAdded) {
                        warnings.add("缺少学期开始日期/节次时间/课程时长，无法换算周次和节次；已输出待人工修正的原始行");
                        unmappedWarningAdded = true;
                    }
                    review = true;
                    unmappedLines.add(formatUnmapped(occ, course, teacher, location));
                    continue;
                }
                int week = weekOf(occ.toLocalDate(), semesterStart);
                if (week < 1 || week > 30) {
                    warnings.add("日期 " + occ.toLocalDate() + " 超出 1-30 周范围，已跳过：" + course);
                    review = true;
                    continue;
                }
                int startMin = occ.getHour() * 60 + occ.getMinute();
                int endMin = endLocal.getHour() * 60 + endLocal.getMinute();
                int[] sections = mapSections(startMin, endMin, sectionStarts, duration);
                if (sections == null) {
                    warnings.add("时间 " + timeRange(occ, endLocal) + " 未匹配到节次表，已跳过："
                        + course + "（" + occ.toLocalDate() + "）");
                    review = true;
                    continue;
                }
                GroupKey key = new GroupKey(occ.getDayOfWeek().getValue(),
                    sections[0], sections[1], course, teacher, location);
                grouped.computeIfAbsent(key, k -> new TreeSet<>()).add(week);
            }
        }

        String text;
        if (!mappingComplete) {
            text = String.join("\n", unmappedLines);
        } else {
            List<String> lines = new ArrayList<>();
            for (Map.Entry<GroupKey, TreeSet<Integer>> e : grouped.entrySet()) {
                GroupKey k = e.getKey();
                for (int[] range : compressWeeks(e.getValue())) {
                    lines.add(DAY_NAMES[k.day()] + " " + k.course() + " " + k.teacher() + " "
                        + sectionLabel(k.startSection(), k.endSection()) + " " + k.location() + " "
                        + weekLabel(range[0], range[1]));
                }
            }
            if (lines.size() > MAX_OUTPUT_LINES) {
                warnings.add("输出行数超过 " + MAX_OUTPUT_LINES + "，已截断");
                review = true;
                lines = new ArrayList<>(lines.subList(0, MAX_OUTPUT_LINES));
            }
            text = String.join("\n", lines);
        }
        boolean needsReview = review || !warnings.isEmpty();
        return new ExtractedTimetable(type, text, false, needsReview, false, warnings);
    }

    private static String decode(byte[] content) {
        String s = new String(content, StandardCharsets.UTF_8);
        if (s.startsWith("﻿")) {
            s = s.substring(1);
        }
        return s;
    }

    private static List<IcsEvent> parseEvents(String text, List<String> warnings) {
        List<String> lines = unfold(text);
        List<IcsEvent> events = new ArrayList<>();
        IcsEvent current = null;
        for (String line : lines) {
            PropertyLine p = parsePropertyLine(line);
            if (p == null) {
                continue;
            }
            if ("BEGIN".equals(p.name()) && "VEVENT".equalsIgnoreCase(p.value().trim())) {
                current = new IcsEvent();
                continue;
            }
            if ("END".equals(p.name()) && "VEVENT".equalsIgnoreCase(p.value().trim())) {
                if (current != null) {
                    events.add(current);
                    current = null;
                }
                continue;
            }
            if (current == null) {
                continue;
            }
            switch (p.name()) {
                case "SUMMARY" -> current.summary = unescape(p.value()).trim();
                case "LOCATION" -> current.location = unescape(p.value()).trim();
                case "DESCRIPTION" -> current.description = unescape(p.value()).trim();
                case "DTSTART" -> current.dtStart = new RawDateValue(p.value().trim(), p.params());
                case "DTEND" -> current.dtEnd = new RawDateValue(p.value().trim(), p.params());
                case "RRULE" -> current.rrule = p.value().trim();
                case "EXDATE" -> current.exDates.add(new RawDateValue(p.value().trim(), p.params()));
                case "RDATE" -> current.hasRdate = true;
                case "RECURRENCE-ID" -> current.recurrenceOverride = true;
                default -> {
                    // 其它字段不影响课表映射
                }
            }
        }
        if (current != null) {
            warnings.add("ICS 存在未闭合的 VEVENT");
        }
        return events;
    }

    /** ICS 折行：以空格/Tab 开头的行接在上一行后面。 */
    private static List<String> unfold(String text) {
        String[] raw = text.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
        List<String> lines = new ArrayList<>();
        for (String line : raw) {
            if ((line.startsWith(" ") || line.startsWith("\t")) && !lines.isEmpty()) {
                int last = lines.size() - 1;
                lines.set(last, lines.get(last) + line.substring(1));
            } else {
                lines.add(line);
            }
        }
        return lines;
    }

    private static PropertyLine parsePropertyLine(String line) {
        if (line == null || line.isBlank()) {
            return null;
        }
        int colon = line.indexOf(':');
        if (colon <= 0) {
            return null;
        }
        String head = line.substring(0, colon);
        String value = line.substring(colon + 1);
        String[] parts = head.split(";");
        String name = parts[0].trim().toUpperCase(Locale.ROOT);
        Map<String, String> params = new LinkedHashMap<>();
        for (int i = 1; i < parts.length; i++) {
            String p = parts[i].trim();
            int eq = p.indexOf('=');
            if (eq > 0) {
                String k = p.substring(0, eq).trim().toUpperCase(Locale.ROOT);
                String v = p.substring(eq + 1).trim();
                if (v.length() >= 2 && v.startsWith("\"") && v.endsWith("\"")) {
                    v = v.substring(1, v.length() - 1);
                }
                params.put(k, v);
            }
        }
        return new PropertyLine(name, params, value);
    }

    private static String unescape(String v) {
        if (v == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            if (c == '\\' && i + 1 < v.length()) {
                char n = v.charAt(i + 1);
                if (n == 'n' || n == 'N') {
                    sb.append('\n');
                    i++;
                } else if (n == ',' || n == ';' || n == '\\') {
                    sb.append(n);
                    i++;
                } else {
                    sb.append(c);
                }
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static IcsDate parseIcsDate(RawDateValue raw, List<String> warnings, String label) {
        if (raw == null || raw.value() == null || raw.value().isBlank()) {
            return null;
        }
        String v = raw.value().trim();
        String valueType = raw.params().getOrDefault("VALUE", "").toUpperCase(Locale.ROOT);
        ZoneId zone = resolveZone(raw.params().get("TZID"), warnings);
        try {
            if (v.endsWith("Z")) {
                LocalDateTime local = LocalDateTime.parse(v.substring(0, v.length() - 1), BASIC_DT);
                return new IcsDate(local, ZoneOffset.UTC, false);
            }
            if ("DATE".equals(valueType) || (v.length() == 8 && !v.contains("T"))) {
                LocalDate d = LocalDate.parse(v, BASIC_DATE);
                return new IcsDate(d.atStartOfDay(), zone, true);
            }
            return new IcsDate(LocalDateTime.parse(v, BASIC_DT), zone, false);
        } catch (Exception e) {
            warnings.add("无法解析 " + label + "：" + v);
            return null;
        }
    }

    private static ZoneId resolveZone(String tzid, List<String> warnings) {
        if (tzid == null || tzid.isBlank()) {
            return DEFAULT_ZONE;
        }
        try {
            return ZoneId.of(tzid);
        } catch (Exception e) {
            warnings.add("无法识别时区 " + tzid + "，按 Asia/Shanghai 处理");
            return DEFAULT_ZONE;
        }
    }

    private static LocalDateTime toDefaultLocal(IcsDate d) {
        ZonedDateTime zoned = d.local().atZone(d.zone()).withZoneSameInstant(DEFAULT_ZONE);
        return zoned.toLocalDateTime().withNano(0);
    }

    /** 展开重复事件；不支持的规则返回 null（只 warning，不硬猜）。 */
    private static List<LocalDateTime> expandOccurrences(IcsEvent ev, LocalDateTime start,
                                                         String course, List<String> warnings) {
        if (ev.rrule == null || ev.rrule.isBlank()) {
            return List.of(start);
        }
        Map<String, String> parts = parseRrule(ev.rrule);
        if (parts == null) {
            warnings.add("RRULE 格式不正确，已跳过事件：" + course);
            return null;
        }
        for (String key : parts.keySet()) {
            if (!ALLOWED_RRULE_KEYS.contains(key)) {
                warnings.add("不支持的重复规则（RRULE=" + ev.rrule + "），已跳过事件：" + course);
                return null;
            }
        }
        if (!"WEEKLY".equals(parts.get("FREQ"))) {
            warnings.add("不支持的重复规则（仅支持 FREQ=WEEKLY）：" + ev.rrule + "，已跳过事件：" + course);
            return null;
        }
        if (!"1".equals(parts.getOrDefault("INTERVAL", "1"))) {
            warnings.add("不支持的重复规则（仅支持 INTERVAL=1）：" + ev.rrule + "，已跳过事件：" + course);
            return null;
        }
        String byday = parts.get("BYDAY");
        if (byday != null) {
            String[] days = byday.split(",");
            if (days.length != 1 || !days[0].trim().equals(weekdayCode(start.getDayOfWeek()))) {
                warnings.add("不支持的重复规则（BYDAY 需与 DTSTART 同一天）：" + ev.rrule + "，已跳过事件：" + course);
                return null;
            }
        }
        Integer count = null;
        if (parts.containsKey("COUNT")) {
            try {
                count = Integer.parseInt(parts.get("COUNT").trim());
                if (count <= 0) {
                    throw new NumberFormatException();
                }
            } catch (NumberFormatException e) {
                warnings.add("RRULE 的 COUNT 不合法，已跳过事件：" + course);
                return null;
            }
        }
        LocalDate untilDate = null;
        if (parts.containsKey("UNTIL")) {
            IcsDate until = parseIcsDate(new RawDateValue(parts.get("UNTIL").trim(), Map.of()),
                warnings, "RRULE UNTIL");
            if (until == null) {
                warnings.add("RRULE 的 UNTIL 不合法，已跳过事件：" + course);
                return null;
            }
            untilDate = toDefaultLocal(until).toLocalDate();
        }
        if (count == null && untilDate == null) {
            warnings.add("RRULE 缺少 COUNT/UNTIL，最多展开 " + MAX_OCCURRENCES + " 次：" + course);
        }
        int limit = MAX_OCCURRENCES;
        if (count != null) {
            limit = Math.min(limit, count);
        }
        List<LocalDateTime> out = new ArrayList<>();
        for (int n = 0; n < limit; n++) {
            LocalDateTime occ = start.plusWeeks(n);
            if (untilDate != null && occ.toLocalDate().isAfter(untilDate)) {
                break;
            }
            out.add(occ);
        }
        boolean truncated = count != null && count > MAX_OCCURRENCES;
        if (count == null && untilDate != null) {
            truncated = !start.plusWeeks(MAX_OCCURRENCES).toLocalDate().isAfter(untilDate);
        }
        if (truncated) {
            warnings.add("重复次数超过 " + MAX_OCCURRENCES + "，已截断：" + course);
        }
        return out;
    }

    private static Map<String, String> parseRrule(String rrule) {
        Map<String, String> out = new LinkedHashMap<>();
        for (String token : rrule.split(";")) {
            if (token.isBlank()) {
                continue;
            }
            int eq = token.indexOf('=');
            if (eq <= 0) {
                return null;
            }
            out.put(token.substring(0, eq).trim().toUpperCase(Locale.ROOT),
                token.substring(eq + 1).trim());
        }
        return out;
    }

    private static String weekdayCode(DayOfWeek dow) {
        return switch (dow) {
            case MONDAY -> "MO";
            case TUESDAY -> "TU";
            case WEDNESDAY -> "WE";
            case THURSDAY -> "TH";
            case FRIDAY -> "FR";
            case SATURDAY -> "SA";
            case SUNDAY -> "SU";
        };
    }

    private static String extractTeacher(String description) {
        if (description == null || description.isBlank()) {
            return "-";
        }
        Matcher m = TEACHER_PATTERN.matcher(description);
        if (m.find()) {
            return cleanToken(m.group(1));
        }
        return "-";
    }

    private static String cleanToken(String s) {
        if (s == null) {
            return "-";
        }
        String t = s.replaceAll("[\\p{Cntrl}]+", " ").trim().replaceAll("\\s+", "_");
        if (t.isEmpty()) {
            return "-";
        }
        return t.length() > 60 ? t.substring(0, 60) : t;
    }

    private static LocalDate parseDate(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        String norm = s.trim().replace('.', '-').replace('/', '-');
        String[] parts = norm.split("-");
        if (parts.length != 3) {
            return null;
        }
        try {
            return LocalDate.of(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]),
                Integer.parseInt(parts[2]));
        } catch (Exception e) {
            return null;
        }
    }

    private static List<Integer> parseSectionTimes(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        List<Integer> out = new ArrayList<>();
        int prev = -1;
        for (String s : raw) {
            int minutes = parseTimeMinutes(s);
            if (minutes < 0 || minutes <= prev) {
                return null;
            }
            out.add(minutes);
            prev = minutes;
        }
        return out;
    }

    private static int parseTimeMinutes(String s) {
        if (s == null) {
            return -1;
        }
        String[] parts = s.trim().split(":");
        if (parts.length != 2) {
            return -1;
        }
        try {
            int h = Integer.parseInt(parts[0]);
            int m = Integer.parseInt(parts[1]);
            if (h < 0 || h > 23 || m < 0 || m > 59) {
                return -1;
            }
            return h * 60 + m;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static int weekOf(LocalDate date, LocalDate semesterStart) {
        long days = ChronoUnit.DAYS.between(semesterStart, date);
        return (int) Math.floorDiv(days, 7) + 1;
    }

    /** 返回 [开始节, 结束节]（1-based）；匹配不可靠返回 null。 */
    private static int[] mapSections(int startMin, int endMin, List<Integer> starts, int duration) {
        int startIdx = -1;
        int best = Integer.MAX_VALUE;
        for (int i = 0; i < starts.size(); i++) {
            int diff = Math.abs(starts.get(i) - startMin);
            if (diff < best) {
                best = diff;
                startIdx = i;
            }
        }
        if (startIdx < 0 || best > MAX_START_DIFF_MINUTES) {
            return null;
        }
        int endIdx = startIdx;
        for (int i = startIdx + 1; i < starts.size(); i++) {
            if (starts.get(i) < endMin) {
                endIdx = i;
            } else {
                break;
            }
        }
        if (endMin > starts.get(endIdx) + duration + MAX_END_OVERFLOW_MINUTES) {
            return null;
        }
        return new int[]{startIdx + 1, endIdx + 1};
    }

    private static List<int[]> compressWeeks(TreeSet<Integer> weeks) {
        List<int[]> out = new ArrayList<>();
        int start = -1;
        int prev = -1;
        for (int w : weeks) {
            if (start < 0) {
                start = w;
                prev = w;
            } else if (w == prev + 1) {
                prev = w;
            } else {
                out.add(new int[]{start, prev});
                start = w;
                prev = w;
            }
        }
        if (start >= 0) {
            out.add(new int[]{start, prev});
        }
        return out;
    }

    private static String sectionLabel(int s, int e) {
        return s == e ? s + "节" : s + "-" + e + "节";
    }

    private static String weekLabel(int s, int e) {
        return s == e ? s + "周" : s + "-" + e + "周";
    }

    private static String timeRange(LocalDateTime start, LocalDateTime end) {
        return String.format("%02d:%02d-%02d:%02d", start.getHour(), start.getMinute(),
            end.getHour(), end.getMinute());
    }

    private static String formatUnmapped(LocalDateTime start, String course, String teacher,
                                         String location) {
        String time = String.format("%02d:%02d", start.getHour(), start.getMinute());
        return DAY_NAMES[start.getDayOfWeek().getValue()] + " " + course + " " + teacher + " "
            + time + " " + location + " 日期:" + start.toLocalDate();
    }

    private record PropertyLine(String name, Map<String, String> params, String value) {}

    private record RawDateValue(String value, Map<String, String> params) {}

    private record IcsDate(LocalDateTime local, ZoneId zone, boolean dateOnly) {}

    private record GroupKey(int day, int startSection, int endSection, String course,
                            String teacher, String location) {}

    private static final class IcsEvent {
        String summary;
        String location;
        String description;
        String rrule;
        RawDateValue dtStart;
        RawDateValue dtEnd;
        List<RawDateValue> exDates = new ArrayList<>();
        boolean hasRdate;
        boolean recurrenceOverride;
    }
}
