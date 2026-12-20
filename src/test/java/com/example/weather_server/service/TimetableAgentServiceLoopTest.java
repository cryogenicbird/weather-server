package com.example.weather_server.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/** 工具循环测试：写入挂起为提案、冲突观察后追问、异常回退单轮 */
class TimetableAgentServiceLoopTest {

    private final LlmClient llm = mock(LlmClient.class);
    private final TimetableAgentService service = new TimetableAgentService(llm);

    private static List<Map<String, String>> msg(String text) {
        return List.of(Map.of("role", "user", "content", text));
    }

    @Test
    void writeToolSuspendsAsProposal() {
        when(llm.chatJson(anyString(), anyString())).thenReturn(
            "{\"tool\":\"move_course\",\"args\":{\"courseName\":\"形势与政策5\","
                + "\"fromDay\":3,\"fromStartSection\":6,\"fromEndSection\":7,"
                + "\"toDay\":4,\"toStartSection\":1,\"toEndSection\":2,\"weeks\":[12]}}");

        Map<String, Object> r = service.chatWithLoop(
            "周三 形势与政策5 陈瀚渝 1-2节 DZ419 10-13周\n"
                + "周三 形势与政策5 陈瀚渝 6-7节 DZ419 10-13周",
            12, msg("把周三6-7节的形势与政策5挪到周四早八"));

        assertEquals("loop", r.get("mode"));
        assertTrue((Boolean) r.get("changed"));
        assertTrue(((String) r.get("newTimetableText"))
            .contains("周四 形势与政策5 陈瀚渝 1-2节 DZ419 12周"));
        assertEquals(1, ((List<?>) r.get("actions")).size());
    }

    @Test
    void crossWeekDeleteThenAddMergesIntoOneProposal() {
        when(llm.chatJson(anyString(), anyString()))
            .thenReturn("{\"tool\":\"delete_course\",\"args\":{\"courseName\":\"形势与政策5\","
                + "\"day\":3,\"startSection\":6,\"endSection\":7,\"weeks\":[10]}}")
            .thenReturn("{\"tool\":\"add_course\",\"args\":{\"courseName\":\"形势与政策5\","
                + "\"teacher\":\"陈瀚渝\",\"location\":\"DZ419\",\"day\":4,"
                + "\"startSection\":6,\"endSection\":7,\"weeks\":[11]}}");

        Map<String, Object> r = service.chatWithLoop(
            "周三 形势与政策5 陈瀚渝 6-7节 DZ419 10-13周",
            10, msg("把这周周三的形势与政策5挪到下周周四"));

        assertTrue((Boolean) r.get("changed"));
        assertEquals(2, ((List<?>) r.get("actions")).size());
        String newText = (String) r.get("newTimetableText");
        assertTrue(newText.contains("周四 形势与政策5 陈瀚渝 6-7节 DZ419 11周"));
        verify(llm, times(2)).chatJson(anyString(), anyString());
    }

    @Test
    void conflictObservationThenFinish() {
        when(llm.chatJson(anyString(), anyString()))
            .thenReturn("{\"tool\":\"add_course\",\"args\":{\"courseName\":\"形势与政策5\","
                + "\"teacher\":\"-\",\"location\":\"DZ419\",\"day\":1,"
                + "\"startSection\":1,\"endSection\":2,\"weeks\":[12]}}")
            .thenReturn("{\"finish\":{\"reply\":\"周一1-2节已被编译原理占用，请选择删除原课或并存\"}}");

        Map<String, Object> r = service.chatWithLoop(
            "周一 编译原理 何冬杰 1-2节 DZ216 1-14周",
            12, msg("周一1-2节加一节形势与政策5"));

        assertFalse((Boolean) r.get("changed"));
        assertTrue(((String) r.get("reply")).contains("占用"));
        assertFalse(((List<?>) r.get("steps")).isEmpty());
    }

    @Test
    void queryThenFinishAnswers() {
        when(llm.chatJson(anyString(), anyString()))
            .thenReturn("{\"tool\":\"query\",\"args\":{\"scope\":\"day\",\"day\":1}}")
            .thenReturn("{\"finish\":{\"reply\":\"周一有编译原理 1-2 节\"}}");

        Map<String, Object> r = service.chatWithLoop(
            "周一 编译原理 何冬杰 1-2节 DZ216 1-14周\n"
                + "周三 形势与政策5 陈瀚渝 6-7节 DZ419 10-13周",
            12, msg("我周一有什么课"));

        assertEquals("loop", r.get("mode"));
        assertFalse((Boolean) r.get("changed"));
        assertTrue(((String) r.get("reply")).contains("编译原理"));
        String firstStep = ((List<?>) r.get("steps")).get(0).toString();
        assertTrue(firstStep.contains("命中1条"));
        assertTrue(firstStep.contains("编译原理"));
    }

    @Test
    void queryThenWriteUsesObservation() {
        when(llm.chatJson(anyString(), anyString()))
            .thenReturn("{\"tool\":\"query\",\"args\":{\"scope\":\"course\","
                + "\"courseName\":\"形势与政策5\"}}")
            .thenReturn("{\"tool\":\"move_course\",\"args\":{\"courseName\":\"形势与政策5\","
                + "\"fromDay\":3,\"fromStartSection\":6,\"fromEndSection\":7,"
                + "\"toDay\":4,\"toStartSection\":1,\"toEndSection\":2,\"weeks\":[12]}}");

        Map<String, Object> r = service.chatWithLoop(
            "周三 形势与政策5 陈瀚渝 1-2节 DZ419 10-13周\n"
                + "周三 形势与政策5 陈瀚渝 6-7节 DZ419 10-13周",
            12, msg("把周三6-7节的形势与政策5挪到周四早八"));

        assertEquals("loop", r.get("mode"));
        assertTrue((Boolean) r.get("changed"));
        assertTrue(((String) r.get("newTimetableText"))
            .contains("周四 形势与政策5 陈瀚渝 1-2节 DZ419 12周"));
    }

    @Test
    void tolerantToChineseDayAndStringWeeks() {
        when(llm.chatJson(anyString(), anyString())).thenReturn(
            "{\"tool\":\"move_course\",\"args\":{\"courseName\":\"形势与政策5\","
                + "\"fromDay\":\"周三\",\"fromStartSection\":6,\"fromEndSection\":7,"
                + "\"toDay\":\"周四\",\"toStartSection\":1,\"toEndSection\":2,"
                + "\"weeks\":\"10-13周\"}}");

        Map<String, Object> r = service.chatWithLoop(
            "周三 形势与政策5 陈瀚渝 1-2节 DZ419 10-13周\n"
                + "周三 形势与政策5 陈瀚渝 6-7节 DZ419 10-13周",
            12, msg("把周三6-7节的形势与政策5挪到周四早八"));

        assertEquals("loop", r.get("mode"));
        assertTrue((Boolean) r.get("changed"));
        String newText = (String) r.get("newTimetableText");
        assertTrue(newText.contains("周四 形势与政策5 陈瀚渝 1-2节 DZ419 10-13周"));
        assertFalse(newText.contains("周三 形势与政策5 陈瀚渝 6-7节"));
    }

    @Test
    void loopFinishReturnsMemoryUpdates() {
        when(llm.chatJson(anyString(), anyString())).thenReturn(
            "{\"finish\":{\"reply\":\"好的\",\"memory\":[\"用户偏好早八课\",\"用户是软工学生\"]}}");

        Map<String, Object> r = service.chatWithLoop(
            "周一 编译原理 何冬杰 1-2节 DZ216 1-14周", 12, msg("你好"));

        assertEquals(2, ((List<?>) r.get("memoryUpdates")).size());
    }

    @Test
    void singleShotReturnsMemoryUpdates() {
        when(llm.chatJson(anyString(), anyString())).thenReturn(
            "{\"reply\":\"好的\",\"actions\":[],\"memory\":[\"用户偏好下午的课\"]}");

        Map<String, Object> r = service.chat(
            "周一 编译原理 何冬杰 1-2节 DZ216 1-14周", 12, msg("你好"));

        assertEquals(1, ((List<?>) r.get("memoryUpdates")).size());
    }

    @Test
    void invalidThenValidJsonIsRetried() {
        when(llm.chatJson(anyString(), anyString()))
            .thenReturn("not json")
            .thenReturn("{\"reply\":\"好的\",\"actions\":[]}");

        Map<String, Object> r = service.chat(
            "周一 编译原理 何冬杰 1-2节 DZ216 1-14周", 12, msg("你好"));

        assertEquals("好的", r.get("reply"));
        verify(llm, times(2)).chatJson(anyString(), anyString());
    }

    @Test
    void invalidLoopOutputFallsBackToSingleShot() {
        ReflectionTestUtils.setField(service, "loopEnabled", true);
        when(llm.chatJson(anyString(), anyString()))
            .thenReturn("not json")
            .thenReturn("{\"reply\":\"好的\",\"actions\":[]}");

        Map<String, Object> r = service.chat(
            "周一 编译原理 何冬杰 1-2节 DZ216 1-14周", 12, msg("你好"));

        assertEquals("好的", r.get("reply"));
    }
}
