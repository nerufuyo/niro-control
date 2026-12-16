#!/usr/bin/env python3
"""Judges the frames tests/shell/tile-glide.sh recorded: rows [ms, label, [[actor.x, translation_x, frame.x, frame.width, actor.y,
translation_y, frame.y, frame.height], ...one per window]]. A window is drawn at actor position + translation. Per frame and window:
  - while the window itself has not moved, its translation only shrinks (moving the picture back before the window has moved draws it a
    whole move away on the other side);
  - in the frame the window moves, the picture goes on from where it was drawn: no further than the spring goes from rest plus the speed
    it already had (that momentum may carry it a frame the old way);
  - at the end of a movement the picture is on its window (a column off view in the ribbon: parked beyond the screen), and a layout come
    back to puts every window where it was the first time;
  - after the lock screen every window is in the tile it had before.
Exits 1 on a failure."""
import json, math, sys

STIFFNESS, DAMPING = 170, 24
SCREEN = 1920

def eased(ms):
    """The share of the way a spring at rest has gone after `ms`."""
    t, w = max(0.0, ms) / 1000, math.sqrt(STIFFNESS)
    z = DAMPING / (2 * w)
    wd = w * math.sqrt(1 - z * z)
    return 1 - math.exp(-z * w * t) * (math.cos(wd * t) + z * w / wd * math.sin(wd * t))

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
    ribbon = label.startswith('ribbon')
    for i in range(n):
        for axis, p, tr in (('x', 0, 1), ('y', 4, 5)):
            before = 0.0
            for (t0, a), (t1, b) in zip(frames, frames[1:]):
                a, b = a[i], b[i]
                drawn0, drawn1 = a[p] + a[tr], b[p] + b[tr]
                step = drawn1 - drawn0
                momentum, before = before, step
                # parking and unparking jump between two places that are both off the screen
                if ribbon and max(abs(a[tr]), abs(b[tr])) >= SCREEN:
                    before = 0.0
                    continue
                worst_step = max(worst_step, abs(step))
                if ribbon:
                    if abs(step) > 400:
                        fail(f"{label}: window {i + 1} {axis}: jumps {step:+.0f} px between two frames")
                    continue
                if a[p] == b[p]:
                    coasting = step * momentum > 0 and abs(step) <= 1.2 * abs(momentum) + 3   # the speed it already had
                    if abs(b[tr]) > abs(a[tr]) + 1 and not coasting:
                        fail(f"{label}: window {i + 1} {axis}: the picture moved {b[tr] - a[tr]:+.0f} px while the window stayed (drawn {drawn0:.0f} -> {drawn1:.0f})")
                    continue
                to_go = b[p] - drawn0
                allowed = eased(t1 - t0 + 17) * abs(to_go) + 1.2 * abs(momentum) + 3
                if abs(step) > allowed or (step * to_go < 0 and step * momentum <= 0 and abs(step) > 3):
                    fail(f"{label}: window {i + 1} {axis}: jumps {step:+.0f} px in the frame it moved (at most {allowed:.0f} toward {b[p]:.0f})")
        last = frames[-1][1][i]
        parked = ribbon and abs(last[1]) >= SCREEN
        if (abs(last[1]) > 0.5 and not parked) or abs(last[5]) > 0.5:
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
# the ribbon: three half-width columns, so one is always off view; it is parked, and comes back gliding
for label in ('ribbon-in', 'ribbon-right', 'ribbon-left'):
    if label not in by:
        fail(f"{label}: no frame was recorded")
        continue
    last = by[label][-1][1]
    off = [i for i, w in enumerate(last) if abs(w[1]) >= SCREEN]
    if len(off) != 1:
        fail(f"{label}: one column should be parked off view, {len(off)} are")
    moving = max(len({round(f[1][i][0] + f[1][i][1]) for f in by[label] if abs(f[1][i][1]) < SCREEN}) for i in range(len(last)))
    if moving < 8:
        fail(f"{label}: the columns jump instead of gliding ({moving} places drawn)")
if 'ribbon-out' in by and any(abs(w[1]) > 0.5 for w in by['ribbon-out'][-1][1]):
    fail("ribbon-out: a column stays parked after the layout changed")
print("TILE_GLIDE_FAILS", fails)
sys.exit(1 if fails else 0)
