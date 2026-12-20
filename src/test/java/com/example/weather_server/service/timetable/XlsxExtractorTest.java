package com.example.weather_server.service.timetable;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;

import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

class XlsxExtractorTest {

    private final XlsxExtractor extractor = new XlsxExtractor();

    private static byte[] workbookBytes(boolean xlsx, boolean withHeader) throws Exception {
        Workbook wb = xlsx ? new XSSFWorkbook() : new HSSFWorkbook();
        try {
            Sheet sheet = wb.createSheet("课表");
            if (withHeader) {
                Row header = sheet.createRow(0);
                String[] days = {"星期一", "星期二", "星期三", "星期四", "星期五", "星期六", "星期日"};
                for (int i = 0; i < days.length; i++) {
                    header.createCell(i).setCellValue(days[i]);
                }
                Row row = sheet.createRow(1);
                row.createCell(0).setCellValue("数据结构 [1-8周] [1-2] D101");
                row.createCell(2).setCellValue("高等数学\n[1-16周] [3-4] A101 / 习题课");
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            wb.write(out);
            return out.toByteArray();
        } finally {
            wb.close();
        }
    }

    @Test
    void extractsXlsxCellsAsRawLines() throws Exception {
        ExtractedTimetable r = extractor.extract(TimetableFileType.XLSX,
            workbookBytes(true, true), ImportMappingOptions.empty());

        assertTrue(r.needsLlm());
        assertFalse(r.needsReview());
        assertTrue(r.text().contains("星期一 | 数据结构 [1-8周] [1-2] D101"));
        assertTrue(r.text().contains("星期三 | 高等数学 / [1-16周] [3-4] A101 / 习题课"));
    }

    @Test
    void extractsXlsCellsAsRawLines() throws Exception {
        ExtractedTimetable r = extractor.extract(TimetableFileType.XLS,
            workbookBytes(false, true), ImportMappingOptions.empty());

        assertEqualsType(TimetableFileType.XLS, r);
        assertTrue(r.text().contains("星期一 | 数据结构"));
    }

    @Test
    void missingHeaderIsParseError() throws Exception {
        assertThrows(TimetableParseException.class,
            () -> extractor.extract(TimetableFileType.XLSX,
                workbookBytes(true, false), ImportMappingOptions.empty()));
    }

    private static void assertEqualsType(TimetableFileType expected, ExtractedTimetable r) {
        org.junit.jupiter.api.Assertions.assertEquals(expected, r.sourceType());
    }
}
