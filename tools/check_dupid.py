#!/usr/bin/env python3
"""Duplicate android:id detection.

Gradle's dataBindingGenBaseClasses fails the whole build with
"<X id='@+id/foo'> conflicts with another tag that has the same ID" and the other
static checks never looked for it. A duplicate is always a leftover from an edit
that deleted half a block, so this is a hard error, not a warning.
"""
import glob, re, sys
import xml.etree.ElementTree as ET

bad = 0
for f in sorted(glob.glob('app/src/main/res/**/*.xml', recursive=True)):
    try:
        ET.parse(f)
    except ET.ParseError as e:
        print(f'XML PARSE ERROR  {f}: {e}')
        bad += 1
        continue
    src = open(f, encoding='utf-8').read()
    ids = re.findall(r'android:id="@\+id/(\w+)"', src)
    seen = {}
    for m in re.finditer(r'android:id="@\+id/(\w+)"', src):
        seen.setdefault(m.group(1), []).append(src[:m.start()].count('\n') + 1)
    for name, lines in seen.items():
        if len(lines) > 1:
            print(f'DUPLICATE ID  {f}: @+id/{name} at lines {lines}')
            bad += 1
print(f'--- {bad} issue(s) ---')
sys.exit(1 if bad else 0)
