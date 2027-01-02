# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright (C) 2026 zickrian
"""examples.py learn|check PART [COUNT]: 3.2 s each, one in three with the name, as a device would send them and as
`spot.rs` hears them, with the sample where the name ends (0: it is not there)."""

import sys

import numpy as np
from scipy.signal import fftconvolve

from sound import LENGTH, RATE, WORK, Board, Corpus, Voices, echo, hear, level, place, warp

what, part, count = sys.argv[1], int(sys.argv[2]), int(sys.argv[3]) if len(sys.argv) > 3 else 1500
random = np.random.default_rng([7, part, len(what)])
checking = what == "check"
voices = Voices(checking)
speech = Corpus("id_dev") if checking else Corpus("id_train", "en_dev")
music, noise, board = Corpus("music_train"), Corpus("noise"), Board()
hard = [] if checking else [sound for path in sorted(WORK.glob("hard_*.npy")) for sound in np.load(path)]


def distance():
    """Where somebody speaks, 0.15 to 1.6 m away, and how loud that is."""
    metres = np.exp(random.uniform(np.log(0.15), np.log(1.6)))
    return metres, 165 / metres * 10 ** (random.normal(0, 3) / 20)


def behind(sound, loud):
    """Something else plays or is said in the room."""
    other = (speech if random.random() < 0.5 else music).cut(random, LENGTH)
    return sound + place(random, other, random.uniform(0.6, 2), loud, 0)[:LENGTH]


def from_afar(dry, own):
    metres, loud = distance()
    return fftconvolve(dry, echo(random, metres))[:LENGTH].astype("float32") * loud / max(own, 1), loud


def name():
    """The name, perhaps with other words of the same voice's level right before or after it."""
    said = voices.one(random, voices.names)
    if random.random() < 0.7:
        said = warp(random, said)
    dry = np.zeros(LENGTH, "float32")
    end = int(random.uniform(1.75, 2.95) * RATE)
    said = said[:end]
    dry[end - len(said) : end] = said
    own = level(said)
    before = end - len(said) - int(random.uniform(0.05, 0.6) * RATE)
    words = min(int(random.uniform(0.4, 1.5) * RATE), before)
    if random.random() < 0.4 and words > 1600:
        other = speech.cut(random, words)
        dry[before - words : before] = other * own / max(level(other), 1) * random.uniform(0.4, 1)
    after = end + int(random.uniform(0.03, 0.5) * RATE)
    if random.random() < 0.5 and LENGTH - after > 1600:
        other = speech.cut(random, LENGTH - after)
        dry[after:] = other * own / max(level(other), 1) * random.uniform(0.5, 1.1)
    heard, loud = from_afar(dry, own)
    return (behind(heard, loud * 10 ** (random.uniform(-22, 5) / 20)) if random.random() < 0.55 else heard), end


def other():
    """Phrases near the name, speech, music, noises, nothing but the room, or what fooled a network before (`hard.py`)."""
    if hard and random.random() < 0.2:
        sound = np.roll(hard[random.integers(len(hard))], random.integers(-8000, 3000)).astype("float32")
        return place(random, sound, random.uniform(0.2, 2), np.exp(random.uniform(np.log(60), np.log(1000))), 0)[:LENGTH]
    kind = random.random()
    if kind < 0.33:
        said = warp(random, voices.one(random, voices.others))
        dry = np.zeros(LENGTH, "float32")
        at = random.integers(0, max(1, LENGTH - len(said)))
        said = said[: LENGTH - at]
        dry[at : at + len(said)] = said
        if random.random() < 0.5:
            at = min(LENGTH, at + len(said) + random.integers(500, 8000))
            more = voices.one(random, voices.others)[: LENGTH - at]
            dry[at : at + len(more)] = more
        heard, loud = from_afar(dry, level(said))
        return behind(heard, loud * 10 ** (random.uniform(-22, 5) / 20)) if random.random() < 0.4 else heard
    loud = np.exp(random.uniform(np.log(40), np.log(1300)))
    if kind < 0.99:
        corpus, near = (speech, 0.2) if kind < 0.75 else (music, 0.4) if kind < 0.93 else (noise, 0.3)
        sound = place(random, corpus.cut(random, LENGTH), random.uniform(near, 2), loud, 0)[:LENGTH]
    else:
        sound = np.zeros(LENGTH, "float32")
    return behind(sound, loud * 10 ** (random.uniform(-15, 3) / 20)) if random.random() < 0.3 else sound


bands, ends = [], []
for i in range(count):
    sound, end = name() if i % 3 == 0 else (other(), 0)
    bands.append(hear(board.sends(random, sound + board.room(random, LENGTH))))
    ends.append(end)
np.savez(WORK / f"{what}_{part}.npz", bands=np.stack(bands), ends=np.array(ends))
print(what, part, count)
