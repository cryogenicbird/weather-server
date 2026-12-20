package com.example.weather_server.service.timetable;

/** 课表导入支持的文件类型（按内容识别，不信任后缀/MIME）。 */
public enum TimetableFileType {
    XLSX("xlsx"),
    XLS("xls"),
    ICS("ics"),
    PDF("pdf"),
    PNG("png"),
    JPEG("jpeg");

    private final String id;

    TimetableFileType(String id) {
        this.id = id;
    }

    public String id() {
        return id;
    }

    public boolean isImage() {
        return this == PNG || this == JPEG;
    }
}
