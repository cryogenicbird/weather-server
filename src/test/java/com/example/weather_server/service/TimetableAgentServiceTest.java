package com.example.weather_server.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

/** agent 执行器纯逻辑测试：不调用 LLM，只验证"动作 → 校验 → 新文本" */
class TimetableAgentServiceTest {

    private final TimetableAgentService service = new TimetableAgentService(null);

    @Test
    void moveOneWeekSplitsCourse() {
        String text = "周五 形势与政策 陈瀚渝 6-7节 D1419 10-13周";
        Map<String, Object> action = Map.<String, Object>of(
            "type", "move_course", "courseName", "形势与政策", "fromDay", 5,
            "toDay", 1, "toStartSection", 1, "toEndSection", 2, "weeks", List.of(12));

        TimetableAgentService.ApplyResult r = service.applyActions(text, 12, List.of(action));

        assertTrue(r.changed());
        assertTrue(r.text().contains("周一 形势与政策 陈瀚渝 1-2节 D1419 12周"));
        assertTrue(r.text().contains("周五 形势与政策 陈瀚渝 6-7节 D1419 10-11周"));
        assertTrue(r.text().contains("周五 形势与政策 陈瀚渝 6-7节 D1419 13周"));
    }

    @Test
    void moveBlocksOnConflict() {
        String text = "周五 形势与政策 陈瀚渝 6-7节 D1419 10-13周\n"
            + "周一 编译原理 何冬杰 1-2节 DZ216 1-14周";
        Map<String, Object> action = Map.<String, Object>of(
            "type", "move_course", "courseName", "形势与政策", "fromDay", 5,
            "toDay", 1, "toStartSection", 1, "toEndSection", 2, "weeks", List.of(12));

        TimetableAgentService.ApplyResult r = service.applyActions(text, 12, List.of(action));

        assertFalse(r.changed());
        assertFalse(r.warnings().isEmpty());
    }

    @Test
    void deleteOneWeekKeepsOtherWeeks() {
        String text = "周三 形势与政策5 陈瀚渝 6-7节 DZ419 10-13周";
        Map<String, Object> action = Map.<String, Object>of(
            "type", "delete_course", "courseName", "形势与政策5", "day", 3, "weeks", List.of(12));

        TimetableAgentService.ApplyResult r = service.applyActions(text, 12, List.of(action));

        assertTrue(r.changed());
        assertFalse(r.text().contains("12周"));
        assertTrue(r.text().contains("10-11周"));
        assertTrue(r.text().contains("13周"));
    }

    @Test
    void addWithBlockReturnsConflicts() {
        String text = "周一 编译原理 何冬杰 1-2节 DZ216 1-14周";
        Map<String, Object> action = Map.<String, Object>of(
            "type", "add_course", "courseName", "形势与政策5", "teacher", "-",
            "location", "DZ419", "day", 1, "startSection", 1, "endSection", 2,
            "weeks", List.of(12));

        TimetableAgentService.ApplyResult r = service.applyActions(text, 12, List.of(action));

        assertFalse(r.changed());
        assertFalse(r.conflicts().isEmpty());
        assertEquals("编译原理", r.conflicts().get(0).get("occupiedBy"));
    }

    @Test
    void addWithReplaceDeletesConflictWeek() {
        String text = "周一 编译原理 何冬杰 1-2节 DZ216 1-14周";
        Map<String, Object> action = Map.<String, Object>of(
            "type", "add_course", "courseName", "形势与政策5", "teacher", "-",
            "location", "DZ419", "day", 1, "startSection", 1, "endSection", 2,
            "weeks", List.of(12), "onConflict", "replace");

        TimetableAgentService.ApplyResult r = service.applyActions(text, 12, List.of(action));

        assertTrue(r.changed());
        assertTrue(r.text().contains("周一 形势与政策5 - 1-2节 DZ419 12周"));
        // 编译原理被按周拆开：1-11 + 13-14
        assertTrue(r.text().contains("周一 编译原理 何冬杰 1-2节 DZ216 1-11周"));
        assertTrue(r.text().contains("周一 编译原理 何冬杰 1-2节 DZ216 13-14周"));
    }

    @Test
    void addWithCoexistKeepsBothCourses() {
        String text = "周一 编译原理 何冬杰 1-2节 DZ216 1-14周";
        Map<String, Object> action = Map.<String, Object>of(
            "type", "add_course", "courseName", "形势与政策5", "teacher", "-",
            "location", "DZ419", "day", 1, "startSection", 1, "endSection", 2,
            "weeks", List.of(12), "onConflict", "coexist");

        TimetableAgentService.ApplyResult r = service.applyActions(text, 12, List.of(action));

        assertTrue(r.changed());
        assertTrue(r.text().contains("周一 编译原理 何冬杰 1-2节 DZ216 1-14周"));
        assertTrue(r.text().contains("周一 形势与政策5 - 1-2节 DZ419 12周"));
    }

    private static final String TWO_SAME_DAY = "周三 形势与政策5 陈瀚渝 1-2节 DZ419 10-13周\n"
        + "周三 形势与政策5 陈瀚渝 6-7节 DZ419 10-13周";

    @Test
    void moveOnlyOneOfTwoSameDaySessions() {
        Map<String, Object> action = Map.<String, Object>of(
            "type", "move_course", "courseName", "形势与政策5", "fromDay", 3,
            "fromStartSection", 6, "fromEndSection", 7,
            "toDay", 4, "toStartSection", 1, "toEndSection", 2, "weeks", List.of(12));

        TimetableAgentService.ApplyResult r = service.applyActions(TWO_SAME_DAY, 12, List.of(action));

        assertTrue(r.changed());
        // 1-2 节那节原样保留
        assertTrue(r.text().contains("周三 形势与政策5 陈瀚渝 1-2节 DZ419 10-13周"));
        // 6-7 节只搬走第 12 周
        assertTrue(r.text().contains("周四 形势与政策5 陈瀚渝 1-2节 DZ419 12周"));
        assertTrue(r.text().contains("周三 形势与政策5 陈瀚渝 6-7节 DZ419 10-11周"));
        assertTrue(r.text().contains("周三 形势与政策5 陈瀚渝 6-7节 DZ419 13周"));
    }

    @Test
    void ambiguousMoveWithoutSectionsIsRejected() {
        Map<String, Object> action = Map.<String, Object>of(
            "type", "move_course", "courseName", "形势与政策5", "fromDay", 3,
            "toDay", 4, "toStartSection", 1, "toEndSection", 2, "weeks", List.of(12));

        TimetableAgentService.ApplyResult r = service.applyActions(TWO_SAME_DAY, 12, List.of(action));

        assertFalse(r.changed());
        assertFalse(r.warnings().isEmpty());
    }

    @Test
    void deleteOnlyOneOfTwoSameDaySessions() {
        Map<String, Object> action = Map.<String, Object>of(
            "type", "delete_course", "courseName", "形势与政策5", "day", 3,
            "startSection", 6, "endSection", 7, "weeks", List.of(12));

        TimetableAgentService.ApplyResult r = service.applyActions(TWO_SAME_DAY, 12, List.of(action));

        assertTrue(r.changed());
        // 1-2 节那节不受影响
        assertTrue(r.text().contains("周三 形势与政策5 陈瀚渝 1-2节 DZ419 10-13周"));
        // 6-7 节删掉第 12 周，前后保留
        assertFalse(r.text().contains("周三 形势与政策5 陈瀚渝 6-7节 DZ419 12周"));
        assertTrue(r.text().contains("周三 形势与政策5 陈瀚渝 6-7节 DZ419 10-11周"));
        assertTrue(r.text().contains("周三 形势与政策5 陈瀚渝 6-7节 DZ419 13周"));
    }
}
