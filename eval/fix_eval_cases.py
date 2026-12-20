# -*- coding: utf-8 -*-
from pathlib import Path
import sys

sys.stdout.reconfigure(encoding='utf-8')
p = Path(r'D:\pros\tt\weather-server\weather-server\weather-server\eval\build_eval_cases.py')
s = p.read_text(encoding='utf-8')

repls = [
(
'''case("AD002", "add_normal", "F", 8,
     "这周五 5-6 节加一节实验补课，教室实验楼E201，第 8 周",
     "add", [add("实验补课", day=5, start=5, end=6, weeks=[8])], True)''',
'''case("AD002", "ambiguity_course", "F", 8,
     "这周五 5-6 节加一节实验补课，教室实验楼E201，第 8 周",
     "clarify", [], False, reply_contains=["哪门", "老师", "实验"])'''
),
(
'''case("SW007", "single_week_split", "E", 11,
     "只删第 11 周周二 5-6 节的大物实验",
     "delete", [delete("大学物理实验", day=2, start=5, end=6, weeks=[11])], True)''',
'''case("SW007", "single_week_split", "E", 11,
     "只删第 9 周周二 5-6 节的大物实验",
     "delete", [delete("大学物理实验", day=2, start=5, end=6, weeks=[9])], True)'''
),
(
'''case("SW010", "single_week_split", "E", 11,
     "只把第 11 周周二 5-6 节的大物实验挪到周四 7-8 节",
     "move", [move("大学物理实验", from_day=2, from_start=5, from_end=6,
                   to_day=4, to_start=7, to_end=8, weeks=[11])], True)''',
'''case("SW010", "single_week_split", "E", 11,
     "只把第 9 周周二 5-6 节的大物实验挪到周四 7-8 节",
     "move", [move("大学物理实验", from_day=2, from_start=5, from_end=6,
                   to_day=4, to_start=7, to_end=8, weeks=[9])], True)'''
),
(
'''case("CL001", "colloquial", "D", 10,
     "这周三早八的大学英语挪到周五早八",
     "move", [move("大学英语", from_day=3, from_start=1, from_end=2,
                   to_day=5, to_start=1, to_end=2, weeks=[10])], True)''',
'''case("CL001", "colloquial", "D", 10,
     "这周三早八的大学英语挪到周五早八",
     "clarify", [], False, reply_contains=["本周", "整门课", "每周", "只改"])'''
),
(
'''expected_counts = {
    "move_normal": 14, "delete_normal": 10, "add_normal": 10,
    "single_week_split": 10, "cross_week": 8, "ambiguity_same_day": 8,
    "conflict_block": 12, "colloquial": 12, "query_chitchat": 10,
    "invalid_action": 6,
}''',
'''expected_counts = {
    "move_normal": 14, "delete_normal": 10, "add_normal": 9,
    "single_week_split": 10, "cross_week": 8, "ambiguity_same_day": 8,
    "ambiguity_course": 1, "conflict_block": 12, "colloquial": 12,
    "query_chitchat": 10, "invalid_action": 6,
}'''
),
]
for old, new in repls:
    if old not in s:
        raise SystemExit('pattern not found:\n' + old[:200])
    s = s.replace(old, new, 1)
p.write_text(s, encoding='utf-8')
print('builder updated')
