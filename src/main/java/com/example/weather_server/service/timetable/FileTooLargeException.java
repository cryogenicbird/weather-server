package com.example.weather_server.service.timetable;

/** 上传文件超过大小限制（HTTP 413, code=4102）。 */
public class FileTooLargeException extends RuntimeException {
    public FileTooLargeException(String message) {
        super(message);
    }
}
