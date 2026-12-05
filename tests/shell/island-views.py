#!/usr/bin/env python3
"""Judges tests/shell/island-steps-views.sh's frames (one row per painted frame: [ms, label, [stage, tab0, status, header, pager]], each actor
[name, x, y, w, h, paint opacity, shown], in screen pixels) while the open island changes width (the lyrics opened or closed, a page of
another width). On every painted frame of a change:
  NO BLANK   the header and the page are there (paint opacity at least SHOWN of 255): content already on screen does not fade out and in again;
  PINNED     the first tab stays near the left edge of the stage and the status near its right edge (at most PIN px from their places at rest):
             nothing is cut by the clip and nothing sits far from its edge while the surface catches up;
  NO JUMP    between two painted frames (not a dropped one) neither moves, against its edge, by more than STEP px.
Exits 1 on a failure."""
import json, sys

SHOWN = 250       # of 255
PIN = 20          # px from the place at rest, against the edge it keeps
STEP = 6          # px against the edge in one painted frame
MAX_GAP_MS = 40   # a later frame is a dropped one
TAB_INSET, STATUS_INSET = 20, -16   # px at rest: the tab from the left edge of the stage, the status's right edge from its right edge

rows = [r for r in json.load(open(sys.argv[1]))]
by, order = {}, []
for r in rows:
    if r[1] not in by:
        order.append(r[1])
    by.setdefault(r[1], []).append(r)
fails = 0
for label in order:
    if label in ('start', 'end'):
        continue
    frames = by[label]
    bad = []
    tabs, statuses = [], []
    for ms, _, (stage, tab, status, header, pager) in frames:
        if header[5] < SHOWN or pager[5] < SHOWN:
            bad.append(f"blank at {ms - frames[0][0]:.0f} ms (header {header[5]}, page {pager[5]})")
        tabs.append((ms, tab[1] - stage[1]))
        statuses.append((ms, status[1] + status[3] - (stage[1] + stage[3])))
    for name, series, rest in (('tab', tabs, TAB_INSET), ('status', statuses, STATUS_INSET)):
        worst = max(abs(v - rest) for _, v in series)
        step = max([abs(b - a) for (ta, a), (tb, b) in zip(series, series[1:]) if tb - ta < MAX_GAP_MS] or [0])
        if worst > PIN:
            bad.append(f"{name} {worst:.0f} px from its place against the edge (at most {PIN})")
        if step > STEP:
            bad.append(f"{name} moved {step:.1f} px against the edge in one frame (at most {STEP})")
    print(("FAIL " if bad else "ok   ") + f"{label:16} {len(frames):4} frames" + ("" if not bad else "  " + "; ".join(sorted(set(bad))[:4])))
    fails += bool(bad)
print("VIEWS_JUDGE", "FAIL" if fails else "PASS")
sys.exit(1 if fails else 0)
