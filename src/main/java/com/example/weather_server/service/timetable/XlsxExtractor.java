package com.example.weather_server.service.timetable;

import java.io.ByteArrayInputStream;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.apache.poi.openxml4j.util.ZipSecureFile;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.springframework.stereotype.Component;

/**
 * Excel 抽取器（xlsx / xls）：复用原有 POI 单元格抽取逻辑。
 * 输出 "星期X | 内容" 文本，交给后续 LLM 归一化。
 */
@Component
public class XlsxExtractor implements TimetableExtractor {

    private static final String[] DAYS = {
        "星期一", "星期二", "星期三", "星期四", "星期五", "星期六", "星期日"
    };
    private static final int MAX_ROWS = 500;
    private static final int MAX_NON_EMPTY_CELLS = 2000;
    private static final long MAX_ZIP_ENTRY_BYTES = 32L * 1024 * 1024;

    @Override
    public Set<TimetableFileType> supportedTypes() {
        return Set.of(TimetableFileType.XLSX, TimetableFileType.XLS);
    }

    @Override
    public ExtractedTimetable extract(TimetableFileType type, byte[] content,
                                      ImportMappingOptions options) {
        String raw = extractCells(content);
        if (raw.isBlank()) {
            throw new TimetableParseException("文件里没有读到课表内容");
        }
        return new ExtractedTimetable(type, raw, true, false, false, List.of());
    }

    /** 把工作簿里每个有内容的单元格转成一行 "星期X | 内容"。 */
    String extractCells(byte[] content) {
        // 防止 xlsx zip bomb：限制单个条目的解压体积/文本体积（POI 自带 inflate ratio 检查）
        ZipSecureFile.setMaxEntrySize(MAX_ZIP_ENTRY_BYTES);
        ZipSecureFile.setMaxTextSize(10L * 1024 * 1024);
        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(content))) {
            if (wb.getNumberOfSheets() == 0) {
                throw new TimetableParseException("Excel 里没有工作表");
            }
            Sheet sheet = wb.getSheetAt(0);
            DataFormatter fmt = new DataFormatter();

            // 第 1 步：找表头行（出现"星期一"的那一行），记下"列号 → 星期名"
            int headerRow = -1;
            Map<Integer, String> colToDay = new HashMap<>();
            int scannedRows = 0;
            for (Row row : sheet) {
                if (++scannedRows > MAX_ROWS) {
                    throw new TimetableParseException("表格行数过多，无法安全解析");
                }
                boolean isHeader = false;
                for (Cell cell : row) {
                    if (fmt.formatCellValue(cell).trim().equals("星期一")) {
                        isHeader = true;
                        break;
                    }
                }
                if (!isHeader) {
                    continue;
                }
                headerRow = row.getRowNum();
                for (Cell cell : row) {
                    String v = fmt.formatCellValue(cell).trim();
                    for (String day : DAYS) {
                        if (day.equals(v)) {
                            colToDay.put(cell.getColumnIndex(), day);
                        }
                    }
                }
                break;
            }
            if (headerRow < 0) {
                throw new TimetableParseException("没找到表头（星期一~星期日），这个表格能识别吗？");
            }

            // 第 2 步：表头以下每个有内容的单元格 → 一行文本
            // 用 Set 去重：部分课表模板会把周六/周日区块重复写两遍，内容完全相同即为重复
            Set<String> lines = new LinkedHashSet<>();
            int nonEmptyCells = 0;
            for (Row row : sheet) {
                if (row.getRowNum() <= headerRow) {
                    continue;
                }
                for (Cell cell : row) {
                    String day = colToDay.get(cell.getColumnIndex());
                    if (day == null) {
                        continue;
                    }
                    String v = fmt.formatCellValue(cell).trim();
                    if (v.isEmpty()) {
                        continue;
                    }
                    if (++nonEmptyCells > MAX_NON_EMPTY_CELLS) {
                        throw new TimetableParseException("表格内容过多，无法安全解析");
                    }
                    // 单元格内换行（多门课）压成 " / "，方便 LLM 分词
                    lines.add(day + " | " + v.replace("\r", " ").replace("\n", " / "));
                }
            }
            return String.join("\n", lines);
        } catch (TimetableParseException e) {
            throw e;
        } catch (Exception e) {
            throw new TimetableParseException("无法解析这个 Excel 文件", e);
        }
    }
}
