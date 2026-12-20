package com.example.weather_server.service.timetable;

import java.util.ArrayList;
import java.util.List;

/**
 * ICS 日期/时间 → 周次/节次的可选映射参数（来自前端已有设置）。
 * 没有这些参数时不硬编码学校作息，而是返回 warnings + needsReview。
 */
public record ImportMappingOptions(
        String semesterStartDate,
        List<String> sectionStartTimes,
        Integer classDurationMinutes) {

    public ImportMappingOptions {
        sectionStartTimes = sectionStartTimes == null ? List.of() : List.copyOf(sectionStartTimes);
    }

    public static ImportMappingOptions empty() {
        return new ImportMappingOptions(null, List.of(), null);
    }

    /** 从 multipart 表单字段解析；解析失败的可选参数按缺失处理，不让请求 500。 */
    public static ImportMappingOptions fromRequest(String semesterStartDate,
                                                   String sectionStartTimes,
                                                   String classDuration) {
        List<String> times = new ArrayList<>();
        if (sectionStartTimes != null && !sectionStartTimes.isBlank()) {
            for (String t : sectionStartTimes.split("[,，;；\\s]+")) {
                if (!t.isBlank()) {
                    times.add(t.trim());
                }
            }
        }
        Integer duration = null;
        if (classDuration != null && !classDuration.isBlank()) {
            try {
                duration = Integer.parseInt(classDuration.trim());
            } catch (NumberFormatException ignored) {
                duration = null;
            }
        }
        return new ImportMappingOptions(
            semesterStartDate == null || semesterStartDate.isBlank() ? null : semesterStartDate.trim(),
            times, duration);
    }

    public boolean hasSemesterStart() {
        return semesterStartDate != null && !semesterStartDate.isBlank();
    }

    public boolean hasSectionTimes() {
        return !sectionStartTimes.isEmpty();
    }

    public boolean hasClassDuration() {
        return classDurationMinutes != null && classDurationMinutes > 0;
    }

    public boolean isComplete() {
        return hasSemesterStart() && hasSectionTimes() && hasClassDuration();
    }
}
