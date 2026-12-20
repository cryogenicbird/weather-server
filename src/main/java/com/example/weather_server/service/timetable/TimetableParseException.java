package com.example.weather_server.service.timetable;

/** 文件内容无法解析为课表（HTTP 422, code=4103）。 */
public class TimetableParseException extends RuntimeException {
    public TimetableParseException(String message) {
        super(message);
    }

    public TimetableParseException(String message, Throwable cause) {
        super(message, cause);
    }
}
