package com.example.weather_server.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockMultipartFile;

import com.example.weather_server.service.TimetableConvertService;
import com.example.weather_server.service.timetable.ExtractedTimetable;
import com.example.weather_server.service.timetable.ImportMappingOptions;
import com.example.weather_server.service.timetable.TimetableFileType;

class LLMControllerTest {

    private final TimetableConvertService service = mock(TimetableConvertService.class);
    private final LLMController controller = new LLMController(service);

    private static MockMultipartFile file() {
        return new MockMultipartFile("file", "table.bin", "application/octet-stream",
            "x".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void keepsTextFieldAndAddsWarningsAndSourceType() {
        when(service.convertFile(any(), any())).thenReturn(new ExtractedTimetable(
            TimetableFileType.ICS, "周一 高等数学 李明 1-2节 A101 1-8周",
            false, true, false, List.of("提示一")));

        Map<String, Object> resp = controller.convertTimetable(file(), null, null, null);

        assertEquals(0, resp.get("code"));
        assertEquals("周一 高等数学 李明 1-2节 A101 1-8周", resp.get("text"));
        assertEquals("ics", resp.get("sourceType"));
        assertEquals(List.of("提示一"), resp.get("warnings"));
        assertEquals(true, resp.get("needsReview"));
        assertEquals(false, resp.get("needsLlm"));
        assertEquals(false, resp.get("needsVlm"));
    }

    @Test
    void optionalMappingParamsAreParsedIntoOptions() {
        when(service.convertFile(any(), any())).thenReturn(new ExtractedTimetable(
            TimetableFileType.ICS, "", false, true, false, List.of("w")));

        controller.convertTimetable(file(), "2026.9.7", "08:30,09:25,10:30", "45");

        ArgumentCaptor<ImportMappingOptions> cap = ArgumentCaptor.forClass(ImportMappingOptions.class);
        verify(service).convertFile(any(), cap.capture());
        ImportMappingOptions opts = cap.getValue();
        assertEquals("2026.9.7", opts.semesterStartDate());
        assertEquals(List.of("08:30", "09:25", "10:30"), opts.sectionStartTimes());
        assertEquals(45, opts.classDurationMinutes());
    }

    @Test
    void missingOptionalParamsProduceEmptyOptions() {
        when(service.convertFile(any(), any())).thenReturn(new ExtractedTimetable(
            TimetableFileType.XLSX, "line", false, false, false, List.of()));

        controller.convertTimetable(file(), "", "  ", "not-a-number");

        ArgumentCaptor<ImportMappingOptions> cap = ArgumentCaptor.forClass(ImportMappingOptions.class);
        verify(service).convertFile(any(), cap.capture());
        ImportMappingOptions opts = cap.getValue();
        assertFalse(opts.hasSemesterStart());
        assertTrue(opts.sectionStartTimes().isEmpty());
        assertFalse(opts.hasClassDuration());
    }
}
