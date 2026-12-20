package com.example.weather_server.service.timetable;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** 与 App 端 parseTextTimetable 相同的标准行格式校验。 */
public final class TimetableLineValidator {

    private TimetableLineValidator() {}

    /** 例：周一 高等数学 李明 1-2节 A101 1-16周（单节/单周也合法）。 */
    private static final Pattern LINE = Pattern.compile(
        "^周([一二三四五六日])\\s+(\\S+)\\s+(\\S+)\\s+(\\d+)(?:-(\\d+))?节\\s+(\\S+)\\s+(\\d+)(?:-(\\d+))?周$");

    public record ValidationResult(int validLines, int invalidLines, List<String> warnings) {
        public boolean hasValidLines() {
            return validLines > 0;
        }

        public boolean allValid() {
            return validLines > 0 && invalidLines == 0;
        }
    }

    public static ValidationResult validate(String text) {
        int valid = 0;
        int invalid = 0;
        List<String> warnings = new ArrayList<>();
        if (text != null) {
            for (String raw : text.split("\\R")) {
                String line = raw.trim();
                if (line.isEmpty()) {
                    continue;
                }
                if (LINE.matcher(line).matches()) {
                    valid++;
                } else {
                    invalid++;
                    if (warnings.size() < 3) {
                        warnings.add("非标准行：" + (line.length() > 60 ? line.substring(0, 60) + "…" : line));
                    }
                }
            }
        }
        if (invalid > 3) {
            warnings.add("另有 " + (invalid - 3) + " 行非标准格式");
        }
        return new ValidationResult(valid, invalid, warnings);
    }
}
