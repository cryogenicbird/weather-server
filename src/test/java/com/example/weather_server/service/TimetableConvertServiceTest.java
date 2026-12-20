package com.example.weather_server.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;

import com.example.weather_server.service.timetable.ExtractedTimetable;
import com.example.weather_server.service.timetable.FileTooLargeException;
import com.example.weather_server.service.timetable.IcsExtractor;
import com.example.weather_server.service.timetable.ImportMappingOptions;
import com.example.weather_server.service.timetable.PdfTextExtractor;
import com.example.weather_server.service.timetable.TimetableFileType;
import com.example.weather_server.service.timetable.TimetableFileTypeDetector;
import com.example.weather_server.service.timetable.TimetableParseException;
import com.example.weather_server.service.timetable.UnsupportedFileTypeException;
import com.example.weather_server.service.timetable.VisionExtractor;
import com.example.weather_server.service.timetable.VisionProcessingException;
import com.example.weather_server.service.timetable.VisionUnavailableException;
import com.example.weather_server.service.timetable.XlsxExtractor;

class TimetableConvertServiceTest {

    private static final String STANDARD_LINE = "周一 数据结构 - 1-2节 D101 1-8周";
    private static final List<String> SECTION_TIMES = List.of(
        "08:30", "09:25", "10:30", "11:25", "13:30", "14:25",
        "15:20", "16:25", "17:20", "19:00", "19:55");

    private LlmClient llm;
    private VisionExtractor vision;
    private TimetableConvertService service;

    @BeforeEach
    void setUp() {
        llm = mock(LlmClient.class);
        vision = mock(VisionExtractor.class);
        service = new TimetableConvertService(llm, new TimetableFileTypeDetector(),
            List.of(new XlsxExtractor(), new IcsExtractor(), new PdfTextExtractor()), vision);
    }

    private static ImportMappingOptions icsOptions() {
        return new ImportMappingOptions("2026.9.7", SECTION_TIMES, 45);
    }

    private static MockMultipartFile file(String filename, String contentType, byte[] content) {
        return new MockMultipartFile("file", filename, contentType, content);
    }

    private static byte[] workbookBytes(boolean xlsx) throws Exception {
        Workbook wb = xlsx ? new XSSFWorkbook() : new HSSFWorkbook();
        try {
            Sheet sheet = wb.createSheet("课表");
            Row header = sheet.createRow(0);
            String[] days = {"星期一", "星期二", "星期三", "星期四", "星期五", "星期六", "星期日"};
            for (int i = 0; i < days.length; i++) {
                header.createCell(i).setCellValue(days[i]);
            }
            sheet.createRow(1).createCell(0).setCellValue("数据结构 [1-8周] [1-2] D101");
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            wb.write(out);
            return out.toByteArray();
        } finally {
            wb.close();
        }
    }

    private static byte[] icsBytes() {
        String ics = "BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\n"
            + "SUMMARY:高等数学\r\nLOCATION:A101\r\n"
            + "DTSTART;TZID=Asia/Shanghai:20260907T083000\r\n"
            + "DTEND;TZID=Asia/Shanghai:20260907T100500\r\n"
            + "END:VEVENT\r\nEND:VCALENDAR\r\n";
        return ics.getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] blankPdf() throws Exception {
        try (PDDocument doc = new PDDocument()) {
            doc.addPage(new PDPage());
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static byte[] textPdf() throws Exception {
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage();
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.beginText();
                cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                cs.newLineAtOffset(50, 700);
                cs.showText("Monday DataStructure 1-2 D101 1-8 weeks, Tuesday English 1-2 B202");
                cs.endText();
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static byte[] pngBytes() {
        return new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0};
    }

    @Test
    void icsIsRoutedByContentDespiteWrongSuffixAndMime() {
        MockMultipartFile f = file("timetable.xlsx",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", icsBytes());

        ExtractedTimetable r = service.convertFile(f, icsOptions());

        assertEquals(TimetableFileType.ICS, r.sourceType());
        assertEquals("周一 高等数学 - 1-2节 A101 1周", r.text());
        assertFalse(r.needsLlm());
        verifyNoInteractions(llm, vision);
    }

    @Test
    void xlsxWithWrongMimeRoutesToLlmNormalization() throws Exception {
        when(llm.chatForTimetable(anyString(), anyString())).thenReturn(STANDARD_LINE);
        MockMultipartFile f = file("table.pdf", "application/pdf", workbookBytes(true));

        ExtractedTimetable r = service.convertFile(f, ImportMappingOptions.empty());

        assertEquals(TimetableFileType.XLSX, r.sourceType());
        assertEquals(STANDARD_LINE, r.text());
        assertFalse(r.needsLlm());
        verify(llm).chatForTimetable(anyString(), anyString());
        verifyNoInteractions(vision);
    }

    @Test
    void xlsIsSupportedByContent() throws Exception {
        when(llm.chatForTimetable(anyString(), anyString())).thenReturn(STANDARD_LINE);
        MockMultipartFile f = file("a.bin", "application/octet-stream", workbookBytes(false));

        ExtractedTimetable r = service.convertFile(f, ImportMappingOptions.empty());

        assertEquals(TimetableFileType.XLS, r.sourceType());
        verify(llm).chatForTimetable(anyString(), anyString());
    }

    @Test
    void unsupportedContentIsRejectedBeforeLlm() {
        MockMultipartFile f = file("a.xlsx", "application/vnd.ms-excel",
            "not a timetable".getBytes(StandardCharsets.UTF_8));

        assertThrows(UnsupportedFileTypeException.class,
            () -> service.convertFile(f, ImportMappingOptions.empty()));
        verifyNoInteractions(llm, vision);
    }

    @Test
    void oversizeFileIsRejectedBeforeDetection() {
        ReflectionTestUtils.setField(service, "maxUploadBytes", 8L);
        byte[] big = new byte[20];
        MockMultipartFile f = file("a.png", "image/png", big);

        assertThrows(FileTooLargeException.class,
            () -> service.convertFile(f, ImportMappingOptions.empty()));
        verifyNoInteractions(llm, vision);
    }

    @Test
    void imageWithVlmDisabledReturnsUnavailable() {
        when(vision.isAvailable()).thenReturn(false);
        MockMultipartFile f = file("a.png", "image/png", pngBytes());

        assertThrows(VisionUnavailableException.class,
            () -> service.convertFile(f, ImportMappingOptions.empty()));
        verifyNoInteractions(llm);
    }

    @Test
    void imageWithVlmEnabledDoesNotCallTextLlmWhenValid() {
        when(vision.isAvailable()).thenReturn(true);
        when(vision.extractImage(eq(TimetableFileType.PNG), any(byte[].class)))
            .thenReturn(new ExtractedTimetable(TimetableFileType.PNG, STANDARD_LINE,
                false, true, false, List.of("图片识别")));
        MockMultipartFile f = file("a.jpeg", "image/jpeg", pngBytes());

        ExtractedTimetable r = service.convertFile(f, ImportMappingOptions.empty());

        assertEquals(TimetableFileType.PNG, r.sourceType());
        assertEquals(STANDARD_LINE, r.text());
        assertTrue(r.warnings().contains("图片识别"));
        verifyNoInteractions(llm);
    }

    @Test
    void scannedPdfWithVlmDisabledIsRejected() throws Exception {
        when(vision.isAvailable()).thenReturn(false);
        MockMultipartFile f = file("scan.pdf", "application/pdf", blankPdf());

        assertThrows(VisionUnavailableException.class,
            () -> service.convertFile(f, ImportMappingOptions.empty()));
        verifyNoInteractions(llm);
    }

    @Test
    void scannedPdfWithVlmEnabledRoutesToVision() throws Exception {
        when(vision.isAvailable()).thenReturn(true);
        when(vision.extractScannedPdf(any(byte[].class)))
            .thenReturn(new ExtractedTimetable(TimetableFileType.PDF, STANDARD_LINE,
                false, true, false, List.of("扫描版")));
        MockMultipartFile f = file("scan.pdf", "application/pdf", blankPdf());

        ExtractedTimetable r = service.convertFile(f, ImportMappingOptions.empty());

        assertEquals(TimetableFileType.PDF, r.sourceType());
        assertEquals(STANDARD_LINE, r.text());
        assertTrue(r.warnings().contains("扫描版"));
        assertTrue(r.warnings().stream().anyMatch(w -> w.contains("扫描版")),
            () -> "warnings=" + r.warnings());
        verifyNoInteractions(llm);
    }

    @Test
    void textPdfUsesLlmNotVlm() throws Exception {
        when(llm.chatForTimetable(anyString(), anyString())).thenReturn(STANDARD_LINE);
        MockMultipartFile f = file("t.pdf", "application/pdf", textPdf());

        ExtractedTimetable r = service.convertFile(f, ImportMappingOptions.empty());

        assertEquals(TimetableFileType.PDF, r.sourceType());
        verify(llm).chatForTimetable(anyString(), anyString());
        verify(vision, never()).extractScannedPdf(any(byte[].class));
        verify(vision, never()).extractImage(any(), any(byte[].class));
    }

    @Test
    void nonStandardLlmOutputIsRejected() throws Exception {
        when(llm.chatForTimetable(anyString(), anyString())).thenReturn("模型说：好的，已帮你转换");
        MockMultipartFile f = file("t.xlsx",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            workbookBytes(true));

        assertThrows(TimetableParseException.class,
            () -> service.convertFile(f, ImportMappingOptions.empty()));
    }

    @Test
    void partiallyInvalidLlmOutputAddsWarningAndNeedsReview() throws Exception {
        when(llm.chatForTimetable(anyString(), anyString())).thenReturn(STANDARD_LINE + "\n这不是标准行");
        MockMultipartFile f = file("t.xlsx",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            workbookBytes(true));

        ExtractedTimetable r = service.convertFile(f, ImportMappingOptions.empty());

        assertTrue(r.needsReview());
        assertTrue(r.warnings().stream().anyMatch(w -> w.contains("非标准行")),
            () -> "warnings=" + r.warnings());
    }

    @Test
    void vlmFailurePropagatesWithoutCallingTextLlm() {
        when(vision.isAvailable()).thenReturn(true);
        when(vision.extractImage(any(), any(byte[].class)))
            .thenThrow(new VisionProcessingException("VLM 服务调用失败"));
        MockMultipartFile f = file("a.png", "image/png", pngBytes());

        assertThrows(VisionProcessingException.class,
            () -> service.convertFile(f, ImportMappingOptions.empty()));
        verifyNoInteractions(llm);
    }

    @Test
    void vlmBudgetRejectionPropagates() {
        when(vision.isAvailable()).thenReturn(true);
        when(vision.extractImage(any(), any(byte[].class)))
            .thenThrow(new AgentBudgetExceededException("今日 AI 助手公共额度已用完"));
        MockMultipartFile f = file("a.png", "image/png", pngBytes());

        assertThrows(AgentBudgetExceededException.class,
            () -> service.convertFile(f, ImportMappingOptions.empty()));
        verifyNoInteractions(llm);
    }

    @Test
    void legacyConvertStillReturnsText() throws Exception {
        when(llm.chatForTimetable(anyString(), anyString())).thenReturn(STANDARD_LINE);
        MockMultipartFile f = file("t.xlsx",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            workbookBytes(true));

        assertEquals(STANDARD_LINE, service.convert(f));
    }
}
