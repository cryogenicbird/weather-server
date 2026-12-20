package com.example.weather_server.service.timetable;

/** 图片 / 扫描版 PDF 的 VLM 抽取抽象；测试可 mock。 */
public interface VisionExtractor {

    boolean isAvailable();

    ExtractedTimetable extractImage(TimetableFileType type, byte[] imageBytes);

    ExtractedTimetable extractScannedPdf(byte[] pdfBytes);
}
