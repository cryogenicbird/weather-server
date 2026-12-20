package com.example.weather_server.service.timetable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.Test;

class TimetableFileTypeDetectorTest {

    private final TimetableFileTypeDetector detector = new TimetableFileTypeDetector();

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] out = new byte[a.length + b.length];
        System.arraycopy(a, 0, out, 0, a.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

    private static byte[] bytes(int... values) {
        byte[] out = new byte[values.length];
        for (int i = 0; i < values.length; i++) {
            out[i] = (byte) values[i];
        }
        return out;
    }

    private static byte[] zipWithEntries(String... names) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            for (String name : names) {
                zip.putNextEntry(new ZipEntry(name));
                zip.write("x".getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return out.toByteArray();
    }

    @Test
    void detectsPdfByMagicEvenWithWrongMimeAndSuffix() {
        byte[] pdf = "%PDF-1.7\n1 0 obj\n".getBytes(StandardCharsets.US_ASCII);
        assertEquals(TimetableFileType.PDF,
            detector.detect("timetable.xlsx", "application/vnd.ms-excel", pdf));
    }

    @Test
    void detectsPngAndJpegByMagic() {
        byte[] png = concat(bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A), new byte[16]);
        byte[] jpeg = concat(bytes(0xFF, 0xD8, 0xFF, 0xE0), new byte[16]);
        assertEquals(TimetableFileType.PNG,
            detector.detect("a.pdf", "application/octet-stream", png));
        assertEquals(TimetableFileType.JPEG,
            detector.detect("a.txt", "text/plain", jpeg));
    }

    @Test
    void detectsXlsxOnlyWhenZipContainsWorkbook() throws Exception {
        byte[] xlsx = zipWithEntries("[Content_Types].xml", "xl/workbook.xml");
        assertEquals(TimetableFileType.XLSX,
            detector.detect("table.pdf", "application/pdf", xlsx));
    }

    @Test
    void plainZipIsNotTreatedAsXlsx() throws Exception {
        byte[] zip = zipWithEntries("hello.txt");
        UnsupportedFileTypeException e = assertThrows(UnsupportedFileTypeException.class,
            () -> detector.detect("timetable.xlsx", "application/vnd.ms-excel", zip));
        assertTrue(e.getMessage().contains("ZIP"));
    }

    @Test
    void detectsXlsByOle2Magic() {
        byte[] xls = bytes(0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1, 0, 0, 0, 0);
        assertEquals(TimetableFileType.XLS,
            detector.detect("a.xlsx", "application/octet-stream", xls));
    }

    @Test
    void detectsIcsWithBomAndLeadingWhitespace() {
        byte[] bom = bytes(0xEF, 0xBB, 0xBF);
        byte[] ics = "\r\n  BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\nEND:VEVENT\r\nEND:VCALENDAR"
            .getBytes(StandardCharsets.UTF_8);
        assertEquals(TimetableFileType.ICS,
            detector.detect("timetable.xlsx", "application/vnd.ms-excel", concat(bom, ics)));
    }

    @Test
    void rejectsEmptyAndUnknownContent() {
        assertThrows(UnsupportedFileTypeException.class,
            () -> detector.detect("a.txt", "text/plain", new byte[0]));
        assertThrows(UnsupportedFileTypeException.class,
            () -> detector.detect("a.xlsx", "application/vnd.ms-excel",
                "just some plain text".getBytes(StandardCharsets.UTF_8)));
    }
}
