#!/usr/bin/env python3
# usage: ui.py find <xml> <text>  -> prints "x y" of best match (exact text/desc first, then contains)
import sys, re, xml.etree.ElementTree as ET
xml, needle = sys.argv[2], sys.argv[3]
root = ET.parse(xml).getroot()
cands = []
for n in root.iter('node'):
    t = (n.get('text') or '') ; d = (n.get('content-desc') or '')
    b = n.get('bounds') or ''
    m = re.findall(r'\d+', b)
    if len(m) != 4: continue
    x1,y1,x2,y2 = map(int, m)
    if x2<=x1 or y2<=y1: continue
    score = None
    if t == needle or d == needle: score = 0
    elif needle in t or needle in d: score = 1
    if score is not None: cands.append((score, y1, (x1+x2)//2, (y1+y2)//2))
if not cands: sys.exit(1)
cands.sort()
print(cands[0][2], cands[0][3])
