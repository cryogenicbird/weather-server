package com.example.weather_server.service.timetable;

import java.util.Set;

/** 单一文件类型的抽取器；由 TimetableConvertService 按检测到的类型路由。 */
public interface TimetableExtractor {

    Set<TimetableFileType> supportedTypes();

    ExtractedTimetable extract(TimetableFileType type, byte[] content, ImportMappingOptions options);
}
