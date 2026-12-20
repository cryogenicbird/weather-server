# -*- coding: utf-8 -*-
from pathlib import Path
import sys

sys.stdout.reconfigure(encoding='utf-8')
p = Path(r'D:\pros\tt\weather-server\weather-server\weather-server\eval\build_eval_cases.py')
s = p.read_text(encoding='utf-8')
old = '''case("CW001", "cross_week", "A", 10,
     "把这周周三的形势与政策5挪到下周同一时间",
     "move_cross_week", [
         delete("形势与政策5", day=3, start=6, end=7, weeks=[10]),
         add("形势与政策5", day=3, start=6, end=7, weeks=[11]),
     ], True)'''
new = '''case("CW001", "cross_week", "A", 10,
     "把这周周三的形势与政策5挪到下周周五 3-4 节",
     "move_cross_week", [
         delete("形势与政策5", day=3, start=6, end=7, weeks=[10]),
         add("形势与政策5", day=5, start=3, end=4, weeks=[11]),
     ], True)'''
if old not in s:
    raise SystemExit('CW001 pattern not found')
s = s.replace(old, new, 1)
p.write_text(s, encoding='utf-8')
print('CW001 updated')
