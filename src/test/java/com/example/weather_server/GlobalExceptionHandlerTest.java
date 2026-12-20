package com.example.weather_server;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

import com.example.weather_server.service.AgentBudgetExceededException;
import com.example.weather_server.service.AgentBudgetUnavailableException;
import com.example.weather_server.service.timetable.FileTooLargeException;
import com.example.weather_server.service.timetable.TimetableParseException;
import com.example.weather_server.service.timetable.UnsupportedFileTypeException;
import com.example.weather_server.service.timetable.VisionProcessingException;
import com.example.weather_server.service.timetable.VisionUnavailableException;

class GlobalExceptionHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    void mapsGlobalBudgetExceededTo429Code4005() {
        ResponseEntity<Map<String, Object>> response = handler.handleBudgetExceeded(
            new AgentBudgetExceededException("今日 AI 助手公共额度已用完，明天 0 点自动恢复"));
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, response.getStatusCode());
        assertEquals(4005, response.getBody().get("code"));
    }

    @Test
    void mapsBudgetUnavailableTo503Code4007() {
        ResponseEntity<Map<String, Object>> response = handler.handleBudgetUnavailable(
            new AgentBudgetUnavailableException("redis down"));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, response.getStatusCode());
        assertEquals(4007, response.getBody().get("code"));
    }

    @Test
    void mapsUnsupportedFileTypeTo415Code4101() {
        ResponseEntity<Map<String, Object>> response = handler.handleUnsupportedFileType(
            new UnsupportedFileTypeException("不支持的文件类型"));
        assertEquals(415, response.getStatusCode().value());
        assertEquals(4101, response.getBody().get("code"));
    }

    @Test
    void mapsFileTooLargeTo413Code4102() {
        ResponseEntity<Map<String, Object>> response = handler.handleFileTooLarge(
            new FileTooLargeException("文件过大"));
        assertEquals(413, response.getStatusCode().value());
        assertEquals(4102, response.getBody().get("code"));

        ResponseEntity<Map<String, Object>> springResponse = handler.handleFileTooLarge(
            new MaxUploadSizeExceededException(10 * 1024 * 1024L));
        assertEquals(413, springResponse.getStatusCode().value());
        assertEquals(4102, springResponse.getBody().get("code"));
    }

    @Test
    void mapsTimetableParseTo422Code4103() {
        ResponseEntity<Map<String, Object>> response = handler.handleTimetableParse(
            new TimetableParseException("解析失败"));
        assertEquals(422, response.getStatusCode().value());
        assertEquals(4103, response.getBody().get("code"));
    }

    @Test
    void mapsVisionUnavailableTo503Code4104() {
        ResponseEntity<Map<String, Object>> response = handler.handleVisionUnavailable(
            new VisionUnavailableException("未配置"));
        assertEquals(503, response.getStatusCode().value());
        assertEquals(4104, response.getBody().get("code"));
    }

    @Test
    void mapsVisionProcessingTo502Code4105() {
        ResponseEntity<Map<String, Object>> response = handler.handleVisionProcessing(
            new VisionProcessingException("VLM 失败"));
        assertEquals(502, response.getStatusCode().value());
        assertEquals(4105, response.getBody().get("code"));
    }
}
