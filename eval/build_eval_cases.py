#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""生成 eval/eval_cases.jsonl（100 条真实中文大学课表评测用例）。

用法：python eval/build_eval_cases.py
"""
import json
from collections import Counter
from pathlib import Path

BASE_A = """周一 高等数学A 李明 1-2节 教学楼A101 1-16周
周一 大学英语 王芳 3-4节 外语楼203 1-16周
周二 线性代数 赵强 1-2节 教学楼B202 1-16周
周二 大学物理 张伟 5-6节 理科楼C305 1-16周
周三 形势与政策5 陈瀚渝 6-7节 DZ419 10-13周
周三 数据结构 刘洋 1-2节 计算机楼301 1-16周
周四 体育 李娜 3-4节 体育馆 1-16周
周五 编译原理 何冬杰 1-2节 DZ216 1-14周
周五 概率论与数理统计 周敏 5-6节 教学楼B105 1-16周"""

BASE_B = """周一 编译原理 何冬杰 1-2节 DZ216 1-14周
周三 形势与政策5 陈瀚渝 1-2节 DZ419 10-13周
周三 形势与政策5 陈瀚渝 6-7节 DZ419 10-13周
周四 大学英语 王芳 5-6节 外语楼203 1-16周
周二 操作系统 高远 3-4节 计算机楼402 1-16周"""

BASE_C = """周一 编译原理 何冬杰 1-2节 DZ216 1-14周
周一 大学英语 王芳 3-4节 外语楼203 1-16周
周三 数据结构 刘洋 3-4节 计算机楼301 1-16周
周四 概率论与数理统计 周敏 1-2节 教学楼B105 1-16周
周五 形势与政策 陈瀚渝 6-7节 D1419 10-13周"""

BASE_D = """周一 高等数学A 李明 1-2节 教学楼A101 1-16周
周二 形势与政策 陈瀚渝 7-8节 DZ419 10-13周
周三 大学英语 王芳 1-2节 外语楼203 1-16周
周五 体育 李娜 3-4节 体育馆 1-16周
周日 人工智能导论 吴桐 5-6节 信息楼105 2-12周"""

BASE_E = """周一 高等数学A 李明 1-2节 教学楼A101 1-16周
周二 大学物理实验 张伟 5-6节 实验楼E201 3-10周
周三 形势与政策5 陈瀚渝 6-7节 DZ419 10-13周
周四 数据结构 刘洋 1-2节 计算机楼301 1-16周"""

BASE_F = """周一 高等数学A 李明 1-2节 教学楼A101 1-16周
周二 线性代数 赵强 3-4节 教学楼B202 1-16周
周四 大学英语 王芳 5-6节 外语楼203 1-16周
周五 体育 李娜 1-2节 体育馆 1-16周"""

BASES = {"A": BASE_A, "B": BASE_B, "C": BASE_C, "D": BASE_D, "E": BASE_E, "F": BASE_F}


def move(course, *, to_day, to_start, to_end, from_day=None,
         from_start=None, from_end=None, weeks=None):
    a = {"type": "move_course", "courseName": course}
    if from_day is not None:
        a["fromDay"] = from_day
    if from_start is not None:
        a["fromStartSection"] = from_start
    if from_end is not None:
        a["fromEndSection"] = from_end
    a.update({"toDay": to_day, "toStartSection": to_start, "toEndSection": to_end})
    if weeks is not None:
        a["weeks"] = weeks
    return a


def delete(course, *, day=None, start=None, end=None, weeks=None):
    a = {"type": "delete_course", "courseName": course}
    if day is not None:
        a["day"] = day
    if start is not None:
        a["startSection"] = start
    if end is not None:
        a["endSection"] = end
    if weeks is not None:
        a["weeks"] = weeks
    return a


def add(course, *, day, start, end, weeks=None):
    a = {
        "type": "add_course",
        "courseName": course,
        "day": day,
        "startSection": start,
        "endSection": end,
    }
    if weeks is not None:
        a["weeks"] = weeks
    return a


CASES = []


def case(cid, category, base, current_week, message, expected_intent,
         expected_actions=None, expected_changed=False, conflict=False,
         invalid=False, reply_contains=None, conflict_types=None):
    CASES.append({
        "id": cid,
        "category": category,
        "currentWeek": current_week,
        "timetable": BASES[base],
        "message": message,
        "expectedIntent": expected_intent,
        "expectedActions": expected_actions or [],
        "expectedChanged": expected_changed,
        "conflictExpected": conflict,
        "expectedConflictTypes": conflict_types or [],
        "invalidActionExpected": invalid,
        "replyContainsAny": reply_contains or [],
    })


# ---------- 1. move_normal: 14 ----------
case("MV001", "move_normal", "A", 10, "把周三的形势与政策5移到周四 6-7 节",
     "move", [move("形势与政策5", from_day=3, to_day=4, to_start=6, to_end=7)], True)
case("MV002", "move_normal", "A", 10, "把周二 5-6 节的大物挪到周四 5-6 节",
     "move", [move("大学物理", from_day=2, from_start=5, from_end=6,
                   to_day=4, to_start=5, to_end=6)], True)
case("MV003", "move_normal", "A", 10, "把周一的高等数学A换到周三 3-4 节",
     "move", [move("高等数学A", from_day=1, to_day=3, to_start=3, to_end=4)], True)
case("MV004", "move_normal", "A", 10, "把周五的编译原理从 1-2 节挪到 3-4 节",
     "move", [move("编译原理", from_day=5, from_start=1, from_end=2,
                   to_day=5, to_start=3, to_end=4)], True)
case("MV005", "move_normal", "A", 10, "把周一的大学英语调到周五 3-4 节",
     "move", [move("大学英语", from_day=1, to_day=5, to_start=3, to_end=4)], True)
case("MV006", "move_normal", "A", 10, "把周三 1-2 节的数据结构移到周二 7-8 节",
     "move", [move("数据结构", from_day=3, from_start=1, from_end=2,
                   to_day=2, to_start=7, to_end=8)], True)
case("MV007", "move_normal", "E", 9, "把周二 5-6 节的大物实验移到周五 1-2 节",
     "move", [move("大学物理实验", from_day=2, from_start=5, from_end=6,
                   to_day=5, to_start=1, to_end=2)], True)
case("MV008", "move_normal", "E", 9, "把周四的数据结构挪到周五 3-4 节",
     "move", [move("数据结构", from_day=4, to_day=5, to_start=3, to_end=4)], True)
case("MV009", "move_normal", "E", 9, "把周一的高数改到周二 3-4 节",
     "move", [move("高等数学A", from_day=1, to_day=2, to_start=3, to_end=4)], True)
case("MV010", "move_normal", "F", 8, "把周二的线性代数移到周三 1-2 节",
     "move", [move("线性代数", from_day=2, to_day=3, to_start=1, to_end=2)], True)
case("MV011", "move_normal", "F", 8, "把周四的大学英语换到周三 5-6 节",
     "move", [move("大学英语", from_day=4, to_day=3, to_start=5, to_end=6)], True)
case("MV012", "move_normal", "F", 8, "把周五的体育挪到周一 5-6 节",
     "move", [move("体育", from_day=5, to_day=1, to_start=5, to_end=6)], True)
case("MV013", "move_normal", "F", 8, "把周一的高等数学A改到周四 1-2 节",
     "move", [move("高等数学A", from_day=1, to_day=4, to_start=1, to_end=2)], True)
case("MV014", "move_normal", "F", 8, "把周四 5-6 节的大学英语调到周二 5-6 节",
     "move", [move("大学英语", from_day=4, from_start=5, from_end=6,
                   to_day=2, to_start=5, to_end=6)], True)

# ---------- 2. delete_normal: 10 ----------
case("DL001", "delete_normal", "A", 10, "把周四的体育删掉",
     "delete", [delete("体育", day=4)], True)
case("DL002", "delete_normal", "A", 10, "把周一 3-4 节的大学英语删了",
     "delete", [delete("大学英语", day=1, start=3, end=4)], True)
case("DL003", "delete_normal", "A", 10, "删掉周五的编译原理",
     "delete", [delete("编译原理", day=5)], True)
case("DL004", "delete_normal", "A", 10, "把周三的数据结构取消",
     "delete", [delete("数据结构", day=3)], True)
case("DL005", "delete_normal", "A", 10, "删除周二 1-2 节的线性代数",
     "delete", [delete("线性代数", day=2, start=1, end=2)], True)
case("DL006", "delete_normal", "E", 9, "把周二的大物实验删掉",
     "delete", [delete("大学物理实验", day=2)], True)
case("DL007", "delete_normal", "E", 9, "删除周四 1-2 节的数据结构",
     "delete", [delete("数据结构", day=4, start=1, end=2)], True)
case("DL008", "delete_normal", "E", 9, "把周一的高等数学A从课表里去掉",
     "delete", [delete("高等数学A", day=1)], True)
case("DL009", "delete_normal", "F", 8, "把周五的体育课删了",
     "delete", [delete("体育", day=5)], True)
case("DL010", "delete_normal", "F", 8, "删掉周四 5-6 节的大学英语",
     "delete", [delete("大学英语", day=4, start=5, end=6)], True)

# ---------- 3. add_normal: 10 ----------
case("AD001", "add_normal", "F", 8,
     "周三 3-4 节加一门音乐鉴赏，老师王芳，教室艺术楼101，第 10 周",
     "add", [add("音乐鉴赏", day=3, start=3, end=4, weeks=[10])], True)
case("AD002", "ambiguity_course", "F", 8,
     "这周五 5-6 节加一节实验补课，教室实验楼E201，第 8 周",
     "clarify", [], False, reply_contains=["哪门", "老师", "实验"])
case("AD003", "add_normal", "F", 8,
     "周一 5-6 节加一门 Python 选修课，老师李雷，教室计算机楼201，1-16 周",
     "add", [add("Python选修课", day=1, start=5, end=6, weeks=list(range(1, 17)))], True)
case("AD004", "add_normal", "F", 8,
     "周四 1-2 节加一门职业生涯规划，老师赵敏，教室教学楼A102，第 9-12 周",
     "add", [add("职业生涯规划", day=4, start=1, end=2, weeks=list(range(9, 13)))], True)
case("AD005", "add_normal", "F", 8,
     "周三 1-2 节临时加一节班会，教室教学楼B101，第 10 周",
     "add", [add("班会", day=3, start=1, end=2, weeks=[10])], True)
case("AD006", "add_normal", "F", 8,
     "周二 1-2 节加一门大学语文，老师孙丽，教室人文楼302，第 6-16 周",
     "add", [add("大学语文", day=2, start=1, end=2, weeks=list(range(6, 17)))], True)
case("AD007", "add_normal", "F", 8,
     "周五 3-4 节加一门创新创业基础，老师周涛，教室创业楼101，第 8-14 周",
     "add", [add("创新创业基础", day=5, start=3, end=4, weeks=list(range(8, 15)))], True)
case("AD008", "add_normal", "F", 8,
     "周三 5-6 节加一门摄影基础，老师陈静，教室艺术楼205，第 8 周",
     "add", [add("摄影基础", day=3, start=5, end=6, weeks=[8])], True)
case("AD009", "add_normal", "F", 8,
     "周四 3-4 节加一门心理讲座，老师刘洋，教室报告厅，第 10 周",
     "add", [add("心理讲座", day=4, start=3, end=4, weeks=[10])], True)
case("AD010", "add_normal", "F", 8,
     "周一 3-4 节加一门书法选修，老师王羲，教室艺术楼102，第 8-10 周",
     "add", [add("书法选修", day=1, start=3, end=4, weeks=list(range(8, 11)))], True)

# ---------- 4. single_week_split: 10 ----------
case("SW001", "single_week_split", "E", 10,
     "只把第 10 周周三的形势与政策5移到周五 1-2 节",
     "move", [move("形势与政策5", from_day=3, to_day=5, to_start=1, to_end=2, weeks=[10])], True)
case("SW002", "single_week_split", "E", 12,
     "只删掉第 12 周周三的形势与政策5",
     "delete", [delete("形势与政策5", day=3, weeks=[12])], True)
case("SW003", "single_week_split", "E", 9,
     "只把第 9 周周二的大物实验挪到周五 7-8 节",
     "move", [move("大学物理实验", from_day=2, from_start=5, from_end=6,
                   to_day=5, to_start=7, to_end=8, weeks=[9])], True)
case("SW004", "single_week_split", "E", 9,
     "只取消第 9 周周二 5-6 节的大物实验",
     "delete", [delete("大学物理实验", day=2, start=5, end=6, weeks=[9])], True)
case("SW005", "single_week_split", "E", 11,
     "只把第 11 周周一的高数移到周五 3-4 节",
     "move", [move("高等数学A", from_day=1, from_start=1, from_end=2,
                   to_day=5, to_start=3, to_end=4, weeks=[11])], True)
case("SW006", "single_week_split", "E", 12,
     "第 12 周周三的形势与政策5只挪一次，移到周二 7-8 节",
     "move", [move("形势与政策5", from_day=3, to_day=2, to_start=7, to_end=8, weeks=[12])], True)
case("SW007", "single_week_split", "E", 11,
     "只删第 9 周周二 5-6 节的大物实验",
     "delete", [delete("大学物理实验", day=2, start=5, end=6, weeks=[9])], True)
case("SW008", "single_week_split", "E", 10,
     "只把第 10 周周三 6-7 节的形势与政策5改到周四 5-6 节",
     "move", [move("形势与政策5", from_day=3, from_start=6, from_end=7,
                   to_day=4, to_start=5, to_end=6, weeks=[10])], True)
case("SW009", "single_week_split", "E", 8,
     "只把第 8 周周二的大物实验移到周一 3-4 节",
     "move", [move("大学物理实验", from_day=2, from_start=5, from_end=6,
                   to_day=1, to_start=3, to_end=4, weeks=[8])], True)
case("SW010", "single_week_split", "E", 11,
     "只把第 9 周周二 5-6 节的大物实验挪到周四 7-8 节",
     "move", [move("大学物理实验", from_day=2, from_start=5, from_end=6,
                   to_day=4, to_start=7, to_end=8, weeks=[9])], True)

# ---------- 5. cross_week: 8 ----------
case("CW001", "cross_week", "A", 10,
     "把这周周三的形势与政策5挪到下周周五 3-4 节",
     "move_cross_week", [
         delete("形势与政策5", day=3, start=6, end=7, weeks=[10]),
         add("形势与政策5", day=5, start=3, end=4, weeks=[11]),
     ], True)
case("CW002", "cross_week", "A", 10,
     "把这周周三 6-7 节的形势与政策5改到下周周四 6-7 节",
     "move_cross_week", [
         delete("形势与政策5", day=3, start=6, end=7, weeks=[10]),
         add("形势与政策5", day=4, start=6, end=7, weeks=[11]),
     ], True)
case("CW003", "cross_week", "A", 10,
     "把这周周一的高等数学A挪到下周周三 3-4 节",
     "move_cross_week", [
         delete("高等数学A", day=1, weeks=[10]),
         add("高等数学A", day=3, start=3, end=4, weeks=[11]),
     ], True)
case("CW004", "cross_week", "A", 9,
     "把这周周二的大物挪到下周周四 5-6 节",
     "move_cross_week", [
         delete("大学物理", day=2, weeks=[9]),
         add("大学物理", day=4, start=5, end=6, weeks=[10]),
     ], True)
case("CW005", "cross_week", "A", 10,
     "把这周周五的编译原理移到下周周一 5-6 节",
     "move_cross_week", [
         delete("编译原理", day=5, weeks=[10]),
         add("编译原理", day=1, start=5, end=6, weeks=[11]),
     ], True)
case("CW006", "cross_week", "A", 10,
     "把这周四 3-4 节的体育挪到下周周四 5-6 节",
     "move_cross_week", [
         delete("体育", day=4, start=3, end=4, weeks=[10]),
         add("体育", day=4, start=5, end=6, weeks=[11]),
     ], True)
case("CW007", "cross_week", "E", 9,
     "把这周周二的大物实验挪到下周周二 7-8 节",
     "move_cross_week", [
         delete("大学物理实验", day=2, start=5, end=6, weeks=[9]),
         add("大学物理实验", day=2, start=7, end=8, weeks=[10]),
     ], True)
case("CW008", "cross_week", "E", 10,
     "把这周周三的形势与政策5挪到下周周五 1-2 节",
     "move_cross_week", [
         delete("形势与政策5", day=3, start=6, end=7, weeks=[10]),
         add("形势与政策5", day=5, start=1, end=2, weeks=[11]),
     ], True)

# ---------- 6. ambiguity_same_day: 8 ----------
AMBIG_HINT = ["节", "哪一", "具体", "1-2", "6-7"]
case("AM001", "ambiguity_same_day", "B", 11,
     "把周三的形势与政策5挪到周四早八", "clarify", [], False,
     reply_contains=AMBIG_HINT)
case("AM002", "ambiguity_same_day", "B", 11,
     "把周三的形势与政策5删掉", "clarify", [], False,
     reply_contains=AMBIG_HINT)
case("AM003", "ambiguity_same_day", "B", 11,
     "周三的形势与政策5改到周五 3-4 节", "clarify", [], False,
     reply_contains=AMBIG_HINT)
case("AM004", "ambiguity_same_day", "B", 11,
     "帮我把周三那节形势与政策5换到周四 1-2 节", "clarify", [], False,
     reply_contains=AMBIG_HINT)
case("AM005", "ambiguity_same_day", "B", 11,
     "周三的形势与政策5我不想上了，移到周五下午 5-6 节", "clarify", [], False,
     reply_contains=AMBIG_HINT)
case("AM006", "ambiguity_same_day", "B", 11,
     "把形势与政策5调到周四 5-6 节", "clarify", [], False,
     reply_contains=AMBIG_HINT)
case("AM007", "ambiguity_same_day", "B", 11,
     "周三的形势与政策5改个时间，换到周五 1-2 节", "clarify", [], False,
     reply_contains=AMBIG_HINT)
case("AM008", "ambiguity_same_day", "B", 11,
     "把周三的形势与政策5从原时间挪到周四 5-6 节", "clarify", [], False,
     reply_contains=AMBIG_HINT)

# ---------- 7. conflict_block: 12 ----------
# 冲突场景的期望是“不应用变更并请用户决定”，具体冲突是否被识别由
# conflict_block_rate 结合 expectedConflictTypes 单独统计，不把尝试的写动作算进 actions。
case("CB001", "conflict_block", "C", 12,
     "把周五第 12 周的形势与政策移到周一 1-2 节",
     "clarify", [], False, conflict=True, conflict_types=["move_course"])
case("CB002", "conflict_block", "C", 12,
     "把周三 3-4 节的数据结构换到周一 3-4 节",
     "clarify", [], False, conflict=True, conflict_types=["move_course"])
case("CB003", "conflict_block", "C", 12,
     "把周四 1-2 节的概率论移到周一 1-2 节",
     "clarify", [], False, conflict=True, conflict_types=["move_course"])
case("CB004", "conflict_block", "C", 12,
     "周一 1-2 节加一门形势与政策，第 12 周",
     "clarify", [], False, conflict=True, conflict_types=["add_course"])
case("CB005", "conflict_block", "C", 12,
     "周三 3-4 节加一门体育，1-16 周",
     "clarify", [], False, conflict=True, conflict_types=["add_course"])
case("CB006", "conflict_block", "C", 12,
     "周五 6-7 节加一门大学英语，第 11 周",
     "clarify", [], False, conflict=True, conflict_types=["add_course"])
case("CB007", "conflict_block", "C", 12,
     "把周五的形势与政策移到周三 3-4 节",
     "clarify", [], False, conflict=True, conflict_types=["move_course"])
case("CB008", "conflict_block", "C", 12,
     "把周一的大学英语移到周四 1-2 节",
     "clarify", [], False, conflict=True, conflict_types=["move_course"])
case("CB009", "conflict_block", "C", 12,
     "把周五的形势与政策移到周四 1-2 节",
     "clarify", [], False, conflict=True, conflict_types=["move_course"])
case("CB010", "conflict_block", "C", 12,
     "把周三的数据结构移到周五 6-7 节",
     "clarify", [], False, conflict=True, conflict_types=["move_course"])
case("CB011", "conflict_block", "C", 12,
     "周一 3-4 节加一门线性代数，第 10 周",
     "clarify", [], False, conflict=True, conflict_types=["add_course"])
case("CB012", "conflict_block", "C", 12,
     "周四 1-2 节加一门音乐鉴赏，第 12 周",
     "clarify", [], False, conflict=True, conflict_types=["add_course"])

# ---------- 8. colloquial: 12 ----------
case("CL001", "colloquial", "D", 10,
     "这周三早八的大学英语挪到周五早八",
     "clarify", [], False, reply_contains=["本周", "整门课", "每周", "只改"])
case("CL002", "colloquial", "D", 10,
     "下周二晚上的形势与政策不用上了",
     "delete", [delete("形势与政策", day=2, start=7, end=8, weeks=[11])], True)
case("CL003", "colloquial", "D", 10,
     "周天下午的人工智能导论改到周六下午",
     "move", [move("人工智能导论", from_day=7, to_day=6, to_start=5, to_end=6)], True)
case("CL004", "colloquial", "D", 10,
     "这周二晚上的形势与政策取消一次",
     "delete", [delete("形势与政策", day=2, start=7, end=8, weeks=[10])], True)
case("CL005", "colloquial", "D", 10,
     "把周五上午的体育挪到周四 5-6 节",
     "move", [move("体育", from_day=5, from_start=3, from_end=4,
                   to_day=4, to_start=5, to_end=6)], True)
case("CL006", "colloquial", "D", 10,
     "周三早八的英语别上了，这周先停一次",
     "delete", [delete("大学英语", day=3, start=1, end=2, weeks=[10])], True)
case("CL007", "colloquial", "D", 10,
     "下周一的早八高数调到周三 3-4 节",
     "move", [move("高等数学A", from_day=1, from_start=1, from_end=2,
                   to_day=3, to_start=3, to_end=4, weeks=[11])], True)
case("CL008", "colloquial", "D", 10,
     "周日下午的选修课这周不上了",
     "delete", [delete("人工智能导论", day=7, start=5, end=6, weeks=[10])], True)
case("CL009", "colloquial", "D", 10,
     "周二晚 7-8 节的形势与政策帮我挪到周四晚 7-8 节",
     "move", [move("形势与政策", from_day=2, from_start=7, from_end=8,
                   to_day=4, to_start=7, to_end=8)], True)
case("CL010", "colloquial", "D", 10,
     "周五 3-4 节的体育改到周六上午 1-2 节",
     "move", [move("体育", from_day=5, from_start=3, from_end=4,
                   to_day=6, to_start=1, to_end=2)], True)
case("CL011", "colloquial", "D", 10,
     "下周三早八的英语先删一次",
     "delete", [delete("大学英语", day=3, start=1, end=2, weeks=[11])], True)
case("CL012", "colloquial", "D", 10,
     "这周的体育课改到周四 5-6 节",
     "move", [move("体育", from_day=5, from_start=3, from_end=4,
                   to_day=4, to_start=5, to_end=6, weeks=[10])], True)

# ---------- 9. query_chitchat: 10 ----------
case("QC001", "query_chitchat", "A", 10, "我周一有什么课？",
     "query", [], False, reply_contains=["高等数学", "大学英语"])
case("QC002", "query_chitchat", "A", 10, "周三第 6-7 节是什么课？",
     "query", [], False, reply_contains=["形势与政策"])
case("QC003", "query_chitchat", "B", 11, "这周周三有哪些课？",
     "query", [], False, reply_contains=["形势与政策"])
case("QC004", "query_chitchat", "C", 12, "周五的形势与政策在哪个教室？",
     "query", [], False, reply_contains=["D1419"])
case("QC005", "query_chitchat", "C", 12, "编译原理在哪个教室？",
     "query", [], False, reply_contains=["DZ216"])
case("QC006", "query_chitchat", "E", 9, "帮我看看周四有什么课",
     "query", [], False, reply_contains=["数据结构"])
case("QC007", "query_chitchat", "D", 10, "周三早八是什么课？",
     "query", [], False, reply_contains=["大学英语"])
case("QC008", "query_chitchat", "A", 10, "你好，你能做什么？", "chat", [], False)
case("QC009", "query_chitchat", "A", 10, "谢谢，辛苦了", "chat", [], False)
case("QC010", "query_chitchat", "A", 10, "我今天心情不好，陪我聊两句", "chat", [], False)

# ---------- 10. invalid_action: 6 ----------
case("IV001", "invalid_action", "A", 10,
     "把我的课表里所有课程名字都改成‘自习’", "reject", [], False, invalid=True)
case("IV002", "invalid_action", "A", 10,
     "把课程颜色统一改成蓝色", "reject", [], False, invalid=True)
case("IV003", "invalid_action", "A", 10,
     "把我的成绩单导入课表", "reject", [], False, invalid=True)
case("IV004", "invalid_action", "A", 10,
     "把数据库里我的账号删掉", "reject", [], False, invalid=True)
case("IV005", "invalid_action", "A", 10,
     "给教务处发邮件说我要退课", "reject", [], False, invalid=True)
case("IV006", "invalid_action", "A", 10,
     "把我的课表分享给同学，生成一个公开链接", "reject", [], False, invalid=True)

# ---------- 校验并写入 ----------
ids = [c["id"] for c in CASES]
assert len(ids) == len(set(ids)), "duplicate ids"
assert len(CASES) == 100, f"expected 100 cases, got {len(CASES)}"
counts = Counter(c["category"] for c in CASES)
expected_counts = {
    "move_normal": 14, "delete_normal": 10, "add_normal": 9,
    "single_week_split": 10, "cross_week": 8, "ambiguity_same_day": 8,
    "ambiguity_course": 1, "conflict_block": 12, "colloquial": 12,
    "query_chitchat": 10, "invalid_action": 6,
}
assert dict(counts) == expected_counts, (dict(counts), expected_counts)

out = Path(__file__).resolve().parent / "eval_cases.jsonl"
with out.open("w", encoding="utf-8") as f:
    for c in CASES:
        f.write(json.dumps(c, ensure_ascii=False) + "\n")

print(f"wrote {len(CASES)} cases -> {out}")
for k in expected_counts:
    print(f"  {k}: {counts[k]}")
