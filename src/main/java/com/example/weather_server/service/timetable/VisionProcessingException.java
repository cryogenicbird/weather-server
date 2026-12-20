package com.example.weather_server.service.timetable;

/** VLM 调用失败或返回内容不合法（HTTP 502, code=4105）。 */
public class VisionProcessingException extends RuntimeException {
    public VisionProcessingException(String message) {
        super(message);
    }

    public VisionProcessingException(String message, Throwable cause) {
        super(message, cause);
    }
}
