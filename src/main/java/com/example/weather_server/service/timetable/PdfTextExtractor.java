package com.example.weather_server.service.timetable;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.stereotype.Component;

/**
 * 文本型 PDF 抽取（PDFBox）。抽不到/过短/乱码时标记 needsVlm，不静默当正常文本。
 * 不在这里实际调用 VLM（由 TimetableConvertService 在配置可用时路由到 VisionExtractor）。
 */
@Component
public class PdfTextExtractor implements TimetableExtractor {

    private static final int MAX_PAGES = 20;
    private static final int MAX_CHARS = 100_000;

    @Override
    public Set<TimetableFileType> supportedTypes() {
        return Set.of(TimetableFileType.PDF);
    }

    @Override
    public ExtractedTimetable extract(TimetableFileType type, byte[] content,
                                      ImportMappingOptions options) {
        List<String> warnings = new ArrayList<>();
        String raw;
        PdfWeekdayLayoutExtractor.LayoutResult layout = null;
        try (PDDocument doc = Loader.loadPDF(content)) {
            int pages = doc.getNumberOfPages();
            if (pages <= 0) {
                throw new TimetableParseException("PDF 没有页面");
            }
            if (pages > MAX_PAGES) {
                warnings.add("PDF 页数较多，仅抽取前 " + MAX_PAGES + " 页");
            }
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setStartPage(1);
            stripper.setEndPage(Math.min(pages, MAX_PAGES));
            raw = stripper.getText(doc);
            try {
                layout = PdfWeekdayLayoutExtractor.extract(doc, Math.min(pages, MAX_PAGES));
            } catch (Exception e) {
                warnings.add("PDF 星期列恢复失败，已回退为纯文本抽取");
            }
        } catch (TimetableParseException e) {
            throw e;
        } catch (Exception e) {
            throw new TimetableParseException("无法解析 PDF 文件", e);
        }

        String text = raw == null ? "" : raw.trim();
        if (text.length() > MAX_CHARS) {
            text = text.substring(0, MAX_CHARS);
            warnings.add("PDF 文本过长，已截断到 " + MAX_CHARS + " 字符");
        }
        if (looksLikeNoText(text)) {
            return new ExtractedTimetable(type, "", false, true, true,
                List.of("PDF 没有可提取文本，可能是扫描版或图片型 PDF"));
        }

        warnings.add("PDF 文本已抽取；表格排版可能错乱，请核对后再保存");
        if (layout != null && !layout.text().isBlank()) {
            text = layout.text();
            if (text.length() > MAX_CHARS) {
                text = text.substring(0, MAX_CHARS);
                warnings.add("PDF 文本过长，已截断到 " + MAX_CHARS + " 字符");
            }
            warnings.add("PDF 已按星期列重排；课程信息仍需人工核对");
            if (layout.skippedWide()) {
                warnings.add("检测到跨列文本（可能是其他课程或实践课程），未自动归入星期，请人工核对");
            }
        } else {
            warnings.add("未识别出星期表头，可能无法可靠判断星期");
        }
        TimetableLineValidator.ValidationResult vr = TimetableLineValidator.validate(text);
        return new ExtractedTimetable(type, text, !vr.allValid(), true, false, warnings);
    }

    /** 文本过短、可读字符比例过低或包含大量替换/控制字符 → 认为没有可用文本。 */
    static boolean looksLikeNoText(String text) {
        if (text == null) {
            return true;
        }
        String compact = text.replaceAll("\\s+", "");
        if (compact.length() < 20) {
            return true;
        }
        long meaningful = compact.codePoints()
            .filter(cp -> Character.isLetterOrDigit(cp) || (cp >= 0x4E00 && cp <= 0x9FFF))
            .count();
        long bad = compact.codePoints()
            .filter(cp -> cp == 0xFFFD || cp < 32)
            .count();
        return meaningful < 10 || meaningful * 5 < compact.length() || bad * 10 > compact.length();
    }
}
