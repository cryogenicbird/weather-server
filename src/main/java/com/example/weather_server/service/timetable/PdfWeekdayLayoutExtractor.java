package com.example.weather_server.service.timetable;

import java.io.IOException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;

/**
 * 文本型课表 PDF 的星期列恢复。
 *
 * <p>PDF 的表格一旦被压成纯文本，星期表头和课程单元格的横向关系就丢了；
 * LLM 只能猜，常见结果是全部归到周一。这里保留 PDFBox 的坐标信息：
 * 先找同一行的“周一...周日”表头，再按表头中心把每个文本块归到对应星期。
 * 只恢复星期列，不解析课程、节次、周次；这些仍交给后续 LLM 和人工预览。</p>
 */
final class PdfWeekdayLayoutExtractor {

    private static final Pattern WEEKDAY =
        Pattern.compile("^(?:星期|周)([一二三四五六日天])$");
    private static final String[] DISPLAY_DAYS = {
        "星期一", "星期二", "星期三", "星期四", "星期五", "星期六", "星期日"
    };
    private static final int DAY_COUNT = 7;
    private static final float HEADER_ROW_TOLERANCE = 4.0f;
    private static final float WIDE_CHUNK_FACTOR = 1.8f;
    private static final Pattern PAGE_METADATA =
        Pattern.compile("^(?:打印时间|打印日期|第\\s*\\d+\\s*页|页码).*");

    private PdfWeekdayLayoutExtractor() {
    }

    /**
     * @return null when no weekday header can be found at all (caller falls back to plain text)
     */
    static LayoutResult extract(PDDocument document, int maxPages) throws IOException {
        List<HeaderRow> previousHeaders = null;
        List<List<Chunk>> byDay = emptyDays();
        boolean skippedWide = false;

        for (int page = 1; page <= Math.min(document.getNumberOfPages(), maxPages); page++) {
            List<Chunk> chunks = collectPageChunks(document, page);
            if (chunks.isEmpty()) {
                continue;
            }

            List<HeaderRow> headers = findHeaderRows(chunks);
            if (!headers.isEmpty()) {
                // 表格跨页时，第一页顶部可能还有上一页最后一行延续下来的课程文字。
                if (previousHeaders != null) {
                    HeaderRow previous = previousHeaders.get(previousHeaders.size() - 1);
                    skippedWide |= assign(chunks, previous.copyAt(Float.NEGATIVE_INFINITY),
                        Float.NEGATIVE_INFINITY, headers.get(0).y() - 1.0f, byDay);
                }

                for (int index = 0; index < headers.size(); index++) {
                    HeaderRow header = headers.get(index);
                    float regionStart = header.y() + 1.0f;
                    float regionEnd = index + 1 < headers.size()
                        ? headers.get(index + 1).y() - 1.0f
                        : Float.MAX_VALUE;
                    skippedWide |= assign(chunks, header, regionStart, regionEnd, byDay);
                }
                previousHeaders = headers;
            } else if (previousHeaders != null) {
                // 表格跨页时表头只出现一次，后面的页沿用上一页最后一个表头。
                HeaderRow previous = previousHeaders.get(previousHeaders.size() - 1);
                skippedWide |= assign(chunks, previous.copyAt(Float.NEGATIVE_INFINITY),
                    Float.NEGATIVE_INFINITY, Float.MAX_VALUE, byDay);
            }
        }

        String text = render(byDay);
        return text.isEmpty() ? null : new LayoutResult(text, skippedWide);
    }

    private static List<List<Chunk>> emptyDays() {
        List<List<Chunk>> byDay = new ArrayList<>();
        for (int day = 0; day < DAY_COUNT; day++) {
            byDay.add(new ArrayList<>());
        }
        return byDay;
    }

    private static boolean assign(List<Chunk> chunks, HeaderRow header,
                                  float regionStart, float regionEnd,
                                  List<List<Chunk>> byDay) {
        boolean skippedWide = false;
        for (Chunk chunk : chunks) {
            if (chunk.y() <= regionStart || chunk.y() >= regionEnd) {
                continue;
            }
            if (PAGE_METADATA.matcher(chunk.text()).matches()) {
                continue;
            }
            int day = header.dayAt(chunk.centerX());
            if (day < 0) {
                continue;
            }
            if (chunk.width() > header.averageSpacing() * WIDE_CHUNK_FACTOR) {
                skippedWide = true;
                continue;
            }
            byDay.get(day).add(chunk);
        }
        return skippedWide;
    }

    private static String render(List<List<Chunk>> byDay) {
        StringBuilder output = new StringBuilder();
        for (int day = 0; day < DAY_COUNT; day++) {
            List<Chunk> dayChunks = byDay.get(day);
            if (dayChunks.isEmpty()) {
                continue;
            }
            dayChunks.sort(Comparator.comparingInt(Chunk::page)
                .thenComparingDouble(Chunk::y)
                .thenComparingDouble(Chunk::x));
            output.append(DISPLAY_DAYS[day]).append(" | ");
            int lastPage = -1;
            float lastY = Float.NaN;
            for (Chunk chunk : dayChunks) {
                if (lastPage >= 0) {
                    if (chunk.page() != lastPage || Math.abs(chunk.y() - lastY) > 2.0f) {
                        output.append('\n');
                    } else {
                        output.append(' ');
                    }
                }
                output.append(chunk.text());
                lastPage = chunk.page();
                lastY = chunk.y();
            }
            output.append('\n');
        }
        return output.toString().trim();
    }

    private static List<Chunk> collectPageChunks(PDDocument document, int page) throws IOException {
        PositionCollector collector = new PositionCollector(page);
        collector.setStartPage(page);
        collector.setEndPage(page);
        collector.getText(document);
        return collector.chunks;
    }

    private static List<HeaderRow> findHeaderRows(List<Chunk> chunks) {
        List<HeaderHit> hits = new ArrayList<>();
        for (Chunk chunk : chunks) {
            Matcher matcher = WEEKDAY.matcher(normalize(chunk.text()));
            if (matcher.matches()) {
                int day = dayIndex(matcher.group(1).charAt(0));
                if (day >= 0) {
                    hits.add(new HeaderHit(day, chunk.x(), chunk.y(), chunk.width()));
                }
            }
        }
        if (hits.isEmpty()) {
            return List.of();
        }
        hits.sort(Comparator.comparingDouble(HeaderHit::y));

        List<List<HeaderHit>> groups = new ArrayList<>();
        for (HeaderHit hit : hits) {
            List<HeaderHit> group = groups.isEmpty() ? null : groups.get(groups.size() - 1);
            if (group == null || Math.abs(group.get(0).y() - hit.y()) > HEADER_ROW_TOLERANCE) {
                group = new ArrayList<>();
                groups.add(group);
            }
            group.add(hit);
        }

        List<HeaderRow> rows = new ArrayList<>();
        for (List<HeaderHit> group : groups) {
            Map<Integer, Float> centers = new LinkedHashMap<>();
            for (HeaderHit hit : group) {
                centers.putIfAbsent(hit.day(), hit.x() + hit.width() / 2f);
            }
            if (centers.size() == DAY_COUNT) {
                float y = 0;
                for (HeaderHit hit : group) {
                    y += hit.y();
                }
                rows.add(new HeaderRow(y / group.size(), centers));
            }
        }
        rows.sort(Comparator.comparingDouble(HeaderRow::y));
        return rows;
    }

    private static String normalize(String text) {
        return Normalizer.normalize(text == null ? "" : text.trim(), Normalizer.Form.NFKC);
    }

    private static int dayIndex(char day) {
        return switch (day) {
            case '一' -> 0;
            case '二' -> 1;
            case '三' -> 2;
            case '四' -> 3;
            case '五' -> 4;
            case '六' -> 5;
            case '日', '天' -> 6;
            default -> -1;
        };
    }

    record LayoutResult(String text, boolean skippedWide) {
    }

    private record Chunk(int page, float x, float y, float width, String text) {
        float centerX() {
            return x + width / 2f;
        }
    }

    private record HeaderHit(int day, float x, float y, float width) {
    }

    private static final class HeaderRow {
        private final float y;
        private final float[] centers = new float[DAY_COUNT];
        private final float averageSpacing;

        private HeaderRow(float y, Map<Integer, Float> dayCenters) {
            this.y = y;
            for (int day = 0; day < DAY_COUNT; day++) {
                centers[day] = dayCenters.get(day);
            }
            averageSpacing = (centers[DAY_COUNT - 1] - centers[0]) / (DAY_COUNT - 1);
        }

        float y() {
            return y;
        }

        HeaderRow copyAt(float newY) {
            Map<Integer, Float> centersByDay = new LinkedHashMap<>();
            for (int day = 0; day < DAY_COUNT; day++) {
                centersByDay.put(day, centers[day]);
            }
            return new HeaderRow(newY, centersByDay);
        }

        int dayAt(float centerX) {
            for (int day = 0; day < DAY_COUNT; day++) {
                float left = day == 0 ? centers[0] - averageSpacing / 2f
                    : (centers[day - 1] + centers[day]) / 2f;
                float right = day == DAY_COUNT - 1
                    ? centers[DAY_COUNT - 1] + averageSpacing / 2f
                    : (centers[day] + centers[day + 1]) / 2f;
                if (centerX >= left && centerX < right) {
                    return day;
                }
            }
            return -1;
        }

        float averageSpacing() {
            return averageSpacing;
        }
    }

    private static final class PositionCollector extends PDFTextStripper {
        private final int page;
        private final List<Chunk> chunks = new ArrayList<>();

        private PositionCollector(int page) throws IOException {
            this.page = page;
        }

        @Override
        protected void writeString(String text, List<TextPosition> textPositions) throws IOException {
            if (text == null || text.isBlank() || textPositions == null || textPositions.isEmpty()) {
                return;
            }
            float width = 0;
            for (TextPosition position : textPositions) {
                width += position.getWidthDirAdj();
            }
            TextPosition first = textPositions.get(0);
            chunks.add(new Chunk(page, first.getXDirAdj(), first.getYDirAdj(), width,
                text.trim().replaceAll("\\s+", " ")));
        }
    }
}
