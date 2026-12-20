package com.example.weather_server.service.timetable;

/** 需要 VLM 能力但服务未配置/不可用（HTTP 503, code=4104）。 */
public class VisionUnavailableException extends RuntimeException {
    public VisionUnavailableException(String message) {
        super(message);
    }
}
