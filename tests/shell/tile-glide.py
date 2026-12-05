#!/usr/bin/env python3
"""Judges the frames tests/shell/tile-glide.sh recorded: rows [ms, label, [[actor.x, translation_x, frame.x, frame.width, actor.y,
translation_y, frame.y, frame.height], ...one per window]]. A window is drawn at actor position + translation. Per frame and window:
  - while the window itself has not moved, its translation only shrinks (moving the picture back before the window has moved draws it a
    whole move away on the other side);
  - in the frame the window moves, the picture goes on from where it was drawn, toward the new place, by no more than the glide does;
  - at the end of a movement the picture is on its window, and a layout come back to puts every window where it was the first time;
  - after the lock screen every window is in the tile it had before.
Exits 1 on a failure."""
import json, sys

GLIDE_MS = 200

def eased(ms):
    """The share of a glide done after `ms` (ease-out cubic)."""
    return 1 - (1 - min(1.0, max(0.0, ms) / GLIDE_MS)) ** 3

rows = json.load(open(sys.argv[1]))
order, by = [], {}
for ms, label, wins in rows:
    if label not in by:
        order.append(label)
    by.setdefault(label, []).append((ms, wins))
fails = 0

def fail(msg):
    global fails
    fails += 1
    print("FAIL", msg)

def rects(wins):
    return [(w[2], w[6], w[3], w[7]) for w in wins]

for label in order:
    frames = by[label]
    n = min(len(w) for _, w in frames)
    worst_step = 0.0
    for i in range(n):
        for axis, p, tr in (('x', 0, 1), ('y', 4, 5)):
            for (t0, a), (t1, b) in zip(frames, frames[1:]):
                a, b = a[i], b[i]
                drawn0, drawn1 = a[p] + a[tr], b[p] + b[tr]
                step = drawn1 - drawn0
                worst_step = max(worst_step, abs(step))
                if a[p] == b[p]:
                    if abs(b[tr]) > abs(a[tr]) + 1:
                        fail(f"{label}: window {i + 1} {axis}: the picture moved {b[tr] - a[tr]:+.0f} px while the window stayed (drawn {drawn0:.0f} -> {drawn1:.0f})")
                    continue
                to_go = b[p] - drawn0
                allowed = eased(t1 - t0 + 17) * abs(to_go) + 3
                if abs(step) > allowed or (step * to_go < 0 and abs(step) > 3):
                    fail(f"{label}: window {i + 1} {axis}: jumps {step:+.0f} px in the frame it moved (at most {allowed:.0f} toward {b[p]:.0f})")
        last = frames[-1][1][i]
        if abs(last[1]) > 0.5 or abs(last[5]) > 0.5:
            fail(f"{label}: window {i + 1} ends with its picture off its frame ({last[1]:.1f}, {last[5]:.1f})")
    print(f"{label:16} {len(frames):4} frames  {n} windows  largest step {worst_step:6.1f} px")

# the same layout again puts the same windows in the same places
first = {label: rects(by[label][0][1]) for label in order}
end = {label: rects(by[label][-1][1]) for label in order}
for label, same_as, at in (('back', 'swap', first), ('unresize', 'swap', first), ('flurry', 'swap', first), ('interrupt', 'resize', end),
                           ('lock', 'promote', end)):
    if label not in end:
        fail(f"{label}: no frame was recorded")
    elif same_as in at:
        n = min(len(end[label]), len(at[same_as]))
        if end[label][:n] != at[same_as][:n]:
            fail(f"{label}: the windows do not end where that layout puts them: {end[label][:n]} != {at[same_as][:n]}")
print("TILE_GLIDE_FAILS", fails)
sys.exit(1 if fails else 0)
