package com.example.weather_server.controller;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import com.example.weather_server.service.TimetableConvertService;
import com.example.weather_server.service.timetable.ExtractedTimetable;
import com.example.weather_server.service.timetable.ImportMappingOptions;

@RestController
public class LLMController {

    private final TimetableConvertService convertService;

    public LLMController(TimetableConvertService convertService) {
        this.convertService = convertService;
    }

    /**
     * 上传课表文件（xlsx/xls/ics/pdf/png/jpg，按内容识别），返回 text + warnings 供前端预览确认。
     * 旧调用只需 text 字段，保持兼容；semesterStartDate / sectionStartTimes / classDuration 为 ICS 映射可选参数。
     */
    @PostMapping("/timetable/convert")
    public Map<String, Object> convertTimetable(
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "semesterStartDate", required = false) String semesterStartDate,
            @RequestParam(value = "sectionStartTimes", required = false) String sectionStartTimes,
            @RequestParam(value = "classDuration", required = false) String classDuration) {
        ImportMappingOptions options = ImportMappingOptions.fromRequest(
            semesterStartDate, sectionStartTimes, classDuration);
        ExtractedTimetable result = convertService.convertFile(file, options);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("code", 0);
        out.put("text", result.text());
        out.put("sourceType", result.sourceType().id());
        out.put("warnings", result.warnings());
        out.put("needsReview", result.needsReview());
        out.put("needsLlm", result.needsLlm());
        out.put("needsVlm", result.needsVlm());
        return out;
    }
}
