package com.example.weather_server.service.timetable;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import org.springframework.stereotype.Component;

/**
 * 按文件内容（魔数/结构）识别课表文件类型。
 * filename 与 contentType 只作为提示，不参与最终判定——前端可能传 application/octet-stream 或错误后缀。
 */
@Component
public class TimetableFileTypeDetector {

    private static final byte[] PDF_MAGIC = {'%', 'P', 'D', 'F', '-'};
    private static final byte[] PNG_MAGIC = {
        (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    };
    private static final byte[] JPEG_MAGIC = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF};
    private static final byte[] ZIP_MAGIC = {'P', 'K', 0x03, 0x04};
    private static final byte[] OLE2_MAGIC = {
        (byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0,
        (byte) 0xA1, (byte) 0xB1, 0x1A, (byte) 0xE1
    };

    private static final int ICS_PROBE_BYTES = 4096;
    private static final int MAX_ZIP_ENTRIES_SCAN = 500;

    public TimetableFileType detect(String filename, String contentType, byte[] content) {
        if (content == null || content.length == 0) {
            throw new UnsupportedFileTypeException("文件为空，无法识别");
        }
        if (startsWith(content, PDF_MAGIC)) {
            return TimetableFileType.PDF;
        }
        if (startsWith(content, PNG_MAGIC)) {
            return TimetableFileType.PNG;
        }
        if (startsWith(content, JPEG_MAGIC)) {
            return TimetableFileType.JPEG;
        }
        if (startsWith(content, OLE2_MAGIC)) {
            return TimetableFileType.XLS;
        }
        if (startsWith(content, ZIP_MAGIC)) {
            if (isOfficeWorkbook(content)) {
                return TimetableFileType.XLSX;
            }
            throw new UnsupportedFileTypeException("这个 ZIP 文件不是 Excel 工作簿（缺少 xl/workbook.xml）");
        }
        if (looksLikeIcs(content)) {
            return TimetableFileType.ICS;
        }
        throw new UnsupportedFileTypeException(
            "不支持的文件类型，目前支持 xlsx / xls / ics / pdf / png / jpg");
    }

    private static boolean startsWith(byte[] content, byte[] magic) {
        if (content.length < magic.length) {
            return false;
        }
        for (int i = 0; i < magic.length; i++) {
            if (content[i] != magic[i]) {
                return false;
            }
        }
        return true;
    }

    /** ZIP 魔数只是前提；再确认它确实是 Office 工作簿（看条目名，不解压内容，避免 zip bomb）。 */
    private static boolean isOfficeWorkbook(byte[] content) {
        Set<String> names = new HashSet<>();
        int entries = 0;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(content))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (++entries > MAX_ZIP_ENTRIES_SCAN) {
                    return false;
                }
                String name = entry.getName();
                if (name != null) {
                    names.add(name.toLowerCase(Locale.ROOT));
                }
                if (names.contains("[content_types].xml") && names.contains("xl/workbook.xml")) {
                    return true;
                }
            }
        } catch (IOException | IllegalArgumentException e) {
            return false;
        }
        return names.contains("[content_types].xml") && names.contains("xl/workbook.xml");
    }

    /** ICS 是文本：去掉 UTF-8 BOM 和空白后探测 BEGIN:VCALENDAR；含 NUL 的按二进制处理。 */
    private static boolean looksLikeIcs(byte[] content) {
        int len = Math.min(content.length, ICS_PROBE_BYTES);
        for (int i = 0; i < len; i++) {
            if (content[i] == 0) {
                return false;
            }
        }
        String probe = new String(content, 0, len, StandardCharsets.UTF_8);
        if (probe.startsWith("﻿")) {
            probe = probe.substring(1);
        }
        probe = probe.stripLeading();
        return probe.toUpperCase(Locale.ROOT).contains("BEGIN:VCALENDAR");
    }
}
