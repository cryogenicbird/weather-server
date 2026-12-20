package com.example.weather_server.service.timetable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.Test;

class IcsExtractorTest {

    private static final List<String> SECTION_TIMES = List.of(
        "08:30", "09:25", "10:30", "11:25", "13:30", "14:25",
        "15:20", "16:25", "17:20", "19:00", "19:55");

    private static ImportMappingOptions options() {
        return new ImportMappingOptions("2026.9.7", SECTION_TIMES, 45);
    }

    private static ExtractedTimetable extract(String ics, ImportMappingOptions options) {
        return extractor().extract(TimetableFileType.ICS,
            ics.getBytes(StandardCharsets.UTF_8), options);
    }

    private static IcsExtractor extractor() {
        return new IcsExtractor();
    }

    private static String event(String body) {
        return "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nBEGIN:VEVENT\r\n" + body
            + "\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n";
    }

    @Test
    void singleEventMapsToStandardLineWithZeroLlm() {
        String ics = event("""
            SUMMARY:高等数学
            LOCATION:教学楼A101
            DESCRIPTION:教师：李明
            DTSTART;TZID=Asia/Shanghai:20260907T083000
            DTEND;TZID=Asia/Shanghai:20260907T100500""");

        ExtractedTimetable r = extract(ics, options());

        assertFalse(r.needsLlm());
        assertEquals("周一 高等数学 李明 1-2节 教学楼A101 1周", r.text());
        assertFalse(r.needsReview(), () -> "warnings=" + r.warnings());
        assertTrue(r.warnings().isEmpty(), () -> "warnings=" + r.warnings());
    }

    @Test
    void weeklyCountCompressesWeeks() {
        String ics = event("""
            SUMMARY:大学物理
            LOCATION:理科楼C305
            DTSTART;TZID=Asia/Shanghai:20260907T083000
            DTEND;TZID=Asia/Shanghai:20260907T100500
            RRULE:FREQ=WEEKLY;COUNT=4""");

        ExtractedTimetable r = extract(ics, options());

        assertEquals("周一 大学物理 - 1-2节 理科楼C305 1-4周", r.text());
        assertFalse(r.needsLlm());
    }

    @Test
    void weeklyUntilAndByDayAreSupported() {
        String ics = event("""
            SUMMARY:大学英语
            LOCATION:外语楼203
            DTSTART;TZID=Asia/Shanghai:20260907T083000
            DTEND;TZID=Asia/Shanghai:20260907T100500
            RRULE:FREQ=WEEKLY;UNTIL=20260928;BYDAY=MO""");

        ExtractedTimetable r = extract(ics, options());

        assertEquals("周一 大学英语 - 1-2节 外语楼203 1-4周", r.text());
        assertFalse(r.needsReview(), () -> "warnings=" + r.warnings());
    }

    @Test
    void utcTimesAreConvertedToAsiaShanghai() {
        String ics = event("""
            SUMMARY:程序设计
            LOCATION:D101
            DTSTART:20260907T003000Z
            DTEND:20260907T020500Z""");

        ExtractedTimetable r = extract(ics, options());

        assertEquals("周一 程序设计 - 1-2节 D101 1周", r.text());
        assertFalse(r.needsLlm());
    }

    @Test
    void exDateExcludesOccurrence() {
        String ics = event("""
            SUMMARY:高等数学
            LOCATION:A101
            DTSTART;TZID=Asia/Shanghai:20260907T083000
            DTEND;TZID=Asia/Shanghai:20260907T100500
            RRULE:FREQ=WEEKLY;COUNT=4
            EXDATE;TZID=Asia/Shanghai:20260914T083000""");

        ExtractedTimetable r = extract(ics, options());

        assertTrue(r.text().contains("周一 高等数学 - 1-2节 A101 1周"));
        assertTrue(r.text().contains("周一 高等数学 - 1-2节 A101 3-4周"));
        assertFalse(r.text().contains("1-4周"));
    }

    @Test
    void unsupportedRruleWarnsAndDoesNotGuess() {
        String ics = event("""
            SUMMARY:形势与政策
            LOCATION:DZ419
            DTSTART;TZID=Asia/Shanghai:20260907T083000
            DTEND;TZID=Asia/Shanghai:20260907T100500
            RRULE:FREQ=DAILY;COUNT=3""");

        ExtractedTimetable r = extract(ics, options());

        assertEquals("", r.text());
        assertTrue(r.needsReview());
        assertTrue(r.warnings().stream().anyMatch(w -> w.contains("不支持")),
            () -> "warnings=" + r.warnings());
        assertTrue(r.warnings().stream().anyMatch(w -> w.contains("形势与政策")),
            () -> "warnings=" + r.warnings());
    }

    @Test
    void unsupportedIntervalAndMultipleByDayAreWarned() {
        String ics = "BEGIN:VCALENDAR\r\n"
            + "BEGIN:VEVENT\r\nSUMMARY:线性代数\r\n"
            + "DTSTART;TZID=Asia/Shanghai:20260907T083000\r\n"
            + "DTEND;TZID=Asia/Shanghai:20260907T100500\r\n"
            + "RRULE:FREQ=WEEKLY;INTERVAL=2;COUNT=3\r\nEND:VEVENT\r\n"
            + "BEGIN:VEVENT\r\nSUMMARY:概率论\r\n"
            + "DTSTART;TZID=Asia/Shanghai:20260907T083000\r\n"
            + "DTEND;TZID=Asia/Shanghai:20260907T100500\r\n"
            + "RRULE:FREQ=WEEKLY;BYDAY=MO,WE;COUNT=3\r\nEND:VEVENT\r\n"
            + "END:VCALENDAR";

        ExtractedTimetable r = extract(ics, options());

        assertTrue(r.needsReview());
        assertTrue(r.warnings().stream().anyMatch(w -> w.contains("INTERVAL=1")),
            () -> "warnings=" + r.warnings());
        assertTrue(r.warnings().stream().anyMatch(w -> w.contains("BYDAY")),
            () -> "warnings=" + r.warnings());
    }

    @Test
    void missingMappingOptionsReturnsUnnormalizedTextAndWarnings() {
        String ics = event("""
            SUMMARY:高等数学
            LOCATION:A101
            DTSTART;TZID=Asia/Shanghai:20260907T083000
            DTEND;TZID=Asia/Shanghai:20260907T100500""");

        ExtractedTimetable r = extract(ics, ImportMappingOptions.empty());

        assertFalse(r.needsLlm());
        assertTrue(r.needsReview());
        assertTrue(r.warnings().stream().anyMatch(w -> w.contains("学期开始")),
            () -> "warnings=" + r.warnings());
        assertTrue(r.text().contains("高等数学"));
        assertTrue(r.text().contains("2026-09-07"));
        assertFalse(r.text().contains("1-2节"), "没有节次参数不应猜节次");
    }

    @Test
    void allDayEventIsSkippedWithWarning() {
        String ics = event("""
            SUMMARY:校运会
            DTSTART;VALUE=DATE:20260907
            DTEND;VALUE=DATE:20260908""");

        ExtractedTimetable r = extract(ics, options());

        assertEquals("", r.text());
        assertTrue(r.needsReview());
        assertTrue(r.warnings().stream().anyMatch(w -> w.contains("全天")),
            () -> "warnings=" + r.warnings());
    }

    @Test
    void foldedLinesAreUnfolded() {
        String ics = event("SUMMARY:高等数\r\n 学\r\nLOCATION:A101\r\n"
            + "DTSTART;TZID=Asia/Shanghai:20260907T083000\r\n"
            + "DTEND;TZID=Asia/Shanghai:20260907T100500");

        ExtractedTimetable r = extract(ics, options());

        assertEquals("周一 高等数学 - 1-2节 A101 1周", r.text());
    }
}
