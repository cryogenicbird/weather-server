package com.example.weather_server;

import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

import com.example.weather_server.service.AgentBudgetExceededException;
import com.example.weather_server.service.AgentBudgetUnavailableException;
import com.example.weather_server.service.timetable.FileTooLargeException;
import com.example.weather_server.service.timetable.TimetableParseException;
import com.example.weather_server.service.timetable.UnsupportedFileTypeException;
import com.example.weather_server.service.timetable.VisionProcessingException;
import com.example.weather_server.service.timetable.VisionUnavailableException;

/** 全局异常处理：统一翻译成 {"code", "message"} + 正确 HTTP 状态码 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    /** 上游和风调用失败 → 502（我们是代理，上游出错就是 Bad Gateway） */
    @ExceptionHandler(WeatherApiException.class)
    public ResponseEntity<Map<String, Object>> handleUpstream(WeatherApiException e) {
        log.error("上游天气服务调用失败", e);
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
            .body(Map.of("code", 5001, "message", e.getMessage()));
    }

    /** 兜底：其余一切 → 500 */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> handleOther(Exception e) {
        log.error("未处理异常", e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
            .body(Map.of("code", 5000, "message", "服务器内部错误"));
    }
    /** 全局每日 Token 预算用完：付费 LLM 不再调用 → 429 / code=4005 */
    @ExceptionHandler(AgentBudgetExceededException.class)
    public ResponseEntity<Map<String, Object>> handleBudgetExceeded(AgentBudgetExceededException e) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
            .body(Map.of("code", 4005, "message", e.getMessage()));
    }

    /** 成本保护 Redis 不可用：fail-closed，避免 Redis 宕机时无限调用付费 LLM → 503 / code=4007 */
    @ExceptionHandler(AgentBudgetUnavailableException.class)
    public ResponseEntity<Map<String, Object>> handleBudgetUnavailable(AgentBudgetUnavailableException e) {
        log.error("成本保护服务不可用，拒绝调用 LLM", e);
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
            .body(Map.of("code", 4007, "message", "成本保护服务暂不可用，请稍后再试"));
    }

    /** 业务校验失败（参数错/用户名重复）→ 400 */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> handleBadRequest(IllegalArgumentException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
            .body(Map.of("code", 4001, "message", e.getMessage()));
}
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Map<String, Object>> handleHttpMessageNotReadable(HttpMessageNotReadableException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
            .body(Map.of("code", 4002, "message", "请求体格式错误（JSON 解析失败）"));
    }

    /** 课表导入：不支持的文件类型 → 415 / code=4101 */
    @ExceptionHandler(UnsupportedFileTypeException.class)
    public ResponseEntity<Map<String, Object>> handleUnsupportedFileType(UnsupportedFileTypeException e) {
        return ResponseEntity.status(415)
            .body(Map.of("code", 4101, "message", e.getMessage()));
    }

    /** 课表导入：文件超过大小限制 → 413 / code=4102 */
    @ExceptionHandler({FileTooLargeException.class, MaxUploadSizeExceededException.class})
    public ResponseEntity<Map<String, Object>> handleFileTooLarge(Exception e) {
        String message = e instanceof FileTooLargeException
            ? e.getMessage() : "文件过大，请上传较小的文件";
        return ResponseEntity.status(413)
            .body(Map.of("code", 4102, "message", message));
    }

    /** 课表导入：内容无法解析 → 422 / code=4103 */
    @ExceptionHandler(TimetableParseException.class)
    public ResponseEntity<Map<String, Object>> handleTimetableParse(TimetableParseException e) {
        return ResponseEntity.status(422)
            .body(Map.of("code", 4103, "message", e.getMessage()));
    }

    /** 课表导入：需要 VLM 但未配置 → 503 / code=4104 */
    @ExceptionHandler(VisionUnavailableException.class)
    public ResponseEntity<Map<String, Object>> handleVisionUnavailable(VisionUnavailableException e) {
        return ResponseEntity.status(503)
            .body(Map.of("code", 4104, "message", e.getMessage()));
    }

    /** 课表导入：VLM 调用失败/输出不合法 → 502 / code=4105 */
    @ExceptionHandler(VisionProcessingException.class)
    public ResponseEntity<Map<String, Object>> handleVisionProcessing(VisionProcessingException e) {
        log.warn("VLM 处理失败：{}", e.getMessage());
        return ResponseEntity.status(502)
            .body(Map.of("code", 4105, "message", e.getMessage()));
    }
}