package com.example.weather_server.service.timetable;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;

class PdfTextExtractorTest {

    private final PdfTextExtractor extractor = new PdfTextExtractor();

    private static byte[] pdfWithText(String text) throws Exception {
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage();
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.beginText();
                cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                cs.newLineAtOffset(50, 700);
                cs.showText(text);
                cs.endText();
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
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
    void textPdfIsExtractedAndNeedsLlmNormalization() throws Exception {
        byte[] pdf = pdfWithText(
            "Monday Math 1-2 A101 1-8 weeks; Tuesday English 3-4 B202 1-16 weeks");

        ExtractedTimetable r = extractor.extract(TimetableFileType.PDF, pdf,
            ImportMappingOptions.empty());

        assertFalse(r.needsVlm());
        assertTrue(r.needsLlm(), "PDF 抽取文本不是标准课表行，需要 LLM 归一化");
        assertTrue(r.needsReview());
        assertTrue(r.text().contains("Monday Math"));
        assertTrue(r.warnings().stream().anyMatch(w -> w.contains("PDF 文本已抽取")));
    }

    @Test
    void emptyPdfMarksNeedsVlmInsteadOfSilentSuccess() throws Exception {
        ExtractedTimetable r = extractor.extract(TimetableFileType.PDF, blankPdf(),
            ImportMappingOptions.empty());

        assertTrue(r.needsVlm());
        assertTrue(r.needsReview());
        assertTrue(r.text().isEmpty());
        assertTrue(r.warnings().stream().anyMatch(w -> w.contains("扫描版")),
            () -> "warnings=" + r.warnings());
    }

    @Test
    void tooShortTextIsTreatedAsNoText() throws Exception {
        assertTrue(PdfTextExtractor.looksLikeNoText("abc"));
        assertTrue(PdfTextExtractor.looksLikeNoText("......"));
        assertFalse(PdfTextExtractor.looksLikeNoText(
            "高等数学 李明 1-2节 A101 1-16周 大学英语 王芳 3-4节 B202 1-16周"));
    }

    @Test
    void brokenPdfIsParseError() {
        byte[] broken = "%PDF-1.7\nnot really a pdf".getBytes(StandardCharsets.US_ASCII);
        assertThrows(TimetableParseException.class,
            () -> extractor.extract(TimetableFileType.PDF, broken, ImportMappingOptions.empty()));
    }
}
