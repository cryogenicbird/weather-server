package com.example.weather_server.service.timetable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.ByteArrayOutputStream;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.example.weather_server.service.AgentBudgetExceededException;

class DefaultVisionExtractorTest {

    private VisionClient visionClient;
    private DefaultVisionExtractor extractor;

    @BeforeEach
    void setUp() {
        visionClient = mock(VisionClient.class);
        extractor = new DefaultVisionExtractor(visionClient);
    }

    private static byte[] blankPdf() throws Exception {
        try (PDDocument doc = new PDDocument()) {
            doc.addPage(new PDPage());
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    @Test
    void disabledVlmReturnsClearUnavailable() throws Exception {
        when(visionClient.isConfigured()).thenReturn(false);
        assertFalse(extractor.isAvailable());
        assertThrows(VisionUnavailableException.class,
            () -> extractor.extractImage(TimetableFileType.PNG, new byte[]{1, 2, 3}));
        assertThrows(VisionUnavailableException.class,
            () -> extractor.extractScannedPdf(blankPdf()));
    }

    @Test
    void imageRecognitionReturnsValidatedTextWithReviewWarning() {
        when(visionClient.isConfigured()).thenReturn(true);
        when(visionClient.recognize(anyString(), any(byte[].class), eq("image/png")))
            .thenReturn(new VisionRecognition(
                "{\"text\":\"周一 高等数学 李明 1-2节 A101 1-8周\",\"warnings\":[\"教室是猜的\"]}",
                10, 20, 30));

        ExtractedTimetable r = extractor.extractImage(TimetableFileType.PNG, new byte[]{1, 2, 3});

        assertEquals(TimetableFileType.PNG, r.sourceType());
        assertEquals("周一 高等数学 李明 1-2节 A101 1-8周", r.text());
        assertFalse(r.needsLlm());
        assertTrue(r.needsReview());
        assertTrue(r.warnings().contains("教室是猜的"));
        assertTrue(r.warnings().stream().anyMatch(w -> w.contains("人工核对")));
    }

    @Test
    void invalidJsonOrNonStandardTextIsRejected() {
        when(visionClient.isConfigured()).thenReturn(true);
        when(visionClient.recognize(anyString(), any(byte[].class), anyString()))
            .thenReturn(new VisionRecognition("not json", 1, 1, 2));
        assertThrows(VisionProcessingException.class,
            () -> extractor.extractImage(TimetableFileType.JPEG, new byte[]{1}));

        when(visionClient.recognize(anyString(), any(byte[].class), anyString()))
            .thenReturn(new VisionRecognition("{\"text\":\"随便写的一段话\",\"warnings\":[]}", 1, 1, 2));
        assertThrows(VisionProcessingException.class,
            () -> extractor.extractImage(TimetableFileType.JPEG, new byte[]{1}));
    }

    @Test
    void budgetRejectionPropagatesWithoutReturningText() {
        when(visionClient.isConfigured()).thenReturn(true);
        when(visionClient.recognize(anyString(), any(byte[].class), anyString()))
            .thenThrow(new AgentBudgetExceededException("今日 AI 助手公共额度已用完"));

        assertThrows(AgentBudgetExceededException.class,
            () -> extractor.extractImage(TimetableFileType.PNG, new byte[]{1}));
    }

    @Test
    void scannedPdfRendersPagesAndCallsVlm() throws Exception {
        when(visionClient.isConfigured()).thenReturn(true);
        when(visionClient.recognize(anyString(), any(byte[].class), eq("image/png")))
            .thenReturn(new VisionRecognition(
                "{\"text\":\"周一 高等数学 李明 1-2节 A101 1-8周\",\"warnings\":[]}", 5, 5, 10));

        ExtractedTimetable r = extractor.extractScannedPdf(blankPdf());

        assertEquals(TimetableFileType.PDF, r.sourceType());
        assertTrue(r.text().contains("周一 高等数学"));
        assertTrue(r.needsReview());
        assertTrue(r.warnings().stream().anyMatch(w -> w.contains("扫描版")),
            () -> "warnings=" + r.warnings());
    }
}
