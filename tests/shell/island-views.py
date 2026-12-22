#!/usr/bin/env python3
"""Judges tests/shell/island-steps-views.sh's frames (one row per painted frame: [ms, label, [stage, tab0, status, header, pager, first]], each actor
[name, x, y, w, h, paint opacity, shown], in screen pixels) while the open island changes width (the lyrics opened or closed, a page of
another width). On every painted frame of a change:
  NO BLANK   the header and the page are there (paint opacity at least SHOWN of 255): content already on screen does not fade out and in again;
  PINNED     the first tab stays near the left edge of the stage and the status near its right edge (at most PIN px from their places at rest):
             nothing is cut by the clip and nothing sits far from its edge while the surface catches up;
  NO JUMP    between two painted frames (not a dropped one) neither moves, against its edge, by more than STEP px.
And for `flip_back` (the page just left is flipped back to while it slides out): it comes in from where it is, never back to nothing, so while
shown its paint opacity stays at LEAST or more, changes by at most FADE a frame and its place moves by at most SLIDE px.
Exits 1 on a failure."""
import json, sys

SHOWN = 250       # of 255
PIN = 20          # px from the place at rest, against the edge it keeps
STEP = 6          # px against the edge in one painted frame
MAX_GAP_MS = 40   # a later frame is a dropped one
FADE = 60         # of 255 in one painted frame (a fade moves about 45)
SLIDE = 12        # px in one painted frame (a slide moves about 9)
LEAST = 30        # of 255: the least a page flipped back to shows while it is still on its way out
TAB_INSET, STATUS_INSET = 12, -16   # px at rest: the heading from the left edge of the stage, the status's right edge from its right edge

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
    for ms, _, (stage, tab, status, header, pager, first) in frames:
        if header[5] < SHOWN or pager[5] < SHOWN:
            bad.append(f"blank at {ms - frames[0][0]:.0f} ms (header {header[5]}, page {pager[5]})")
        tabs.append((ms, tab[1] - stage[1]))
        statuses.append((ms, status[1] + status[3] - (stage[1] + stage[3])))
    for name, series, rest in (('heading', tabs, TAB_INSET), ('status', statuses, STATUS_INSET)):
        worst = max(abs(v - rest) for _, v in series)
        step = max([abs(b - a) for (ta, a), (tb, b) in zip(series, series[1:]) if tb - ta < MAX_GAP_MS] or [0])
        if worst > PIN:
            bad.append(f"{name} {worst:.0f} px from its place against the edge (at most {PIN})")
        if step > STEP:
            bad.append(f"{name} moved {step:.1f} px against the edge in one frame (at most {STEP})")
    if label == 'flip_back':
        # the first page, in the stage's own pixels: shown, it never falls to nothing, and no frame fades or moves it more than a slide does
        firsts = [(r[0], r[2][5], r[2][5][1] - r[2][0][1]) for r in frames]
        least = min(f[5] for _, f, _ in firsts if f[6])
        if least < LEAST:
            bad.append(f"the first page was down to {least} of 255 while shown (it must come back from where it was, at least {LEAST})")
        for (ta, a, xa), (tb, b, xb) in zip(firsts, firsts[1:]):
            if tb - ta < MAX_GAP_MS and a[6] and b[6]:
                if abs(b[5] - a[5]) > FADE:
                    bad.append(f"the first page's opacity went {a[5]} -> {b[5]} in one frame (at most {FADE})")
                if abs(xb - xa) > SLIDE:
                    bad.append(f"the first page moved {abs(xb - xa):.0f} px in one frame (at most {SLIDE})")
    print(("FAIL " if bad else "ok   ") + f"{label:16} {len(frames):4} frames" + ("" if not bad else "  " + "; ".join(sorted(set(bad))[:4])))
    fails += bool(bad)
print("VIEWS_JUDGE", "FAIL" if fails else "PASS")
sys.exit(1 if fails else 0)
