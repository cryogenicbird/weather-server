package com.example.weather_server.service.timetable;

import java.util.List;

/**
 * 文件抽取结果（统一 IR 就是标准课表行文本）。
 * text 可能是标准行文本，也可能是等待人工修正的未归一化文本；warnings 必须随 text 一起返回前端预览。
 */
public record ExtractedTimetable(
        TimetableFileType sourceType,
        String text,
        boolean needsLlm,
        boolean needsReview,
        boolean needsVlm,
        List<String> warnings) {

    public ExtractedTimetable {
        text = text == null ? "" : text;
        warnings = warnings == null ? List.of() : List.copyOf(warnings);
    }
}
