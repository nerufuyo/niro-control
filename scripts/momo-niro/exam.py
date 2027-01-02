# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright (C) 2026 zickrian
"""exam.py [PROCESSES]: how many calls the network hears, by distance and by what plays, and how often it wakes for
nothing in hours of speech and music. Voices, speech and music are none it has learned from."""

import sys
from concurrent.futures import ProcessPoolExecutor

import numpy as np
import torch
from scipy.signal import fftconvolve

from net import Net, times
from sound import LENGTH, RATE, WORK, Board, Corpus, Voices, echo, hear, level, place

PLAYING = [("a quiet room", None, 0)] + [(f"{name.split('_')[0]} at {loud}", name, loud) for loud in (150, 390) for name in ("id_test", "music_test")]
METRES = (0.2, 0.5, 1.0)
LIMITS = [round(limit, 1) for limit in np.arange(0, 12, 0.5)]
MINUTE = 60 * RATE


def net():
    torch.set_num_threads(1)
    net = Net()
    net.load_state_dict(torch.load(WORK / "net.pt"))
    return net.eval()


@torch.no_grad()
def calls(job):
    (number, (playing, corpus, loud)), metres = job
    random = np.random.default_rng([number, int(metres * 10)])
    board, voices, bands = Board(), Voices([str(WORK / "say_id_ID-news_tts-medium.npz")]), []
    end = int(2.2 * RATE)
    for said in voices.names:
        said = said.astype("float32")[-end:]
        dry = np.zeros(LENGTH, "float32")
        dry[end - len(said) : end] = said
        sound = fftconvolve(dry, echo(random, metres))[:LENGTH].astype("float32") * 165 / metres / level(said)
        if corpus:
            sound += place(random, Corpus(corpus).cut(random, LENGTH), random.uniform(0.5, 1.5), loud, 0)[:LENGTH]
        bands.append(hear(board.sends(random, sound + board.room(random, LENGTH, (-2, 2)))))
    scores = net()(torch.tensor(np.stack(bands)))
    now, _ = times(torch.full((len(bands),), end), scores.shape[1], 0.1, 0.6)
    return playing, metres, scores.masked_fill(~now, -99).max(1)[0].numpy()


@torch.no_grad()
def wakes(job):
    """For each limit, how often a minute of this wakes it (2 s deaf after each)."""
    corpus, minute = job
    random = np.random.default_rng([len(corpus), minute])
    board, loud = Board(), (390, 150)[minute % 2]
    sound = np.asarray(Corpus(corpus).parts[0][minute * MINUTE : (minute + 1) * MINUTE], "float32")
    sound = place(random, sound, random.uniform(0.4, 1.5), loud, 0)[:MINUTE] + board.room(random, MINUTE, (-2, 2))
    scores = net()(torch.tensor(hear(board.sends(random, sound))[None]))[0, 80:].numpy()
    counts = []
    for limit in LIMITS:
        count, last = 0, -999
        for at in np.where(scores > limit)[0]:
            count += at - last > 100
            last = at
        counts.append(count)
    return corpus, counts


if __name__ == "__main__":
    minutes = [(name, i) for name in ("id_test", "en_test", "music_test") for i in range(len(Corpus(name).parts[0]) // MINUTE)]
    with ProcessPoolExecutor(int(sys.argv[1]) if len(sys.argv) > 1 else 4) as pool:
        heard = list(pool.map(calls, [(playing, metres) for playing in enumerate(PLAYING) for metres in METRES]))
        woken = list(pool.map(wakes, minutes, chunksize=8))
    hours = len(minutes) / 60
    print(f"limit  false wakes in {hours:.1f} h (speech id, en, music)  calls heard at", *(f"{metres} m" for metres in METRES), "in a quiet room")
    for i, limit in enumerate(LIMITS):
        false = [sum(counts[i] for corpus, counts in woken if corpus == name) for name in ("id_test", "en_test", "music_test")]
        rates = [f"{np.mean(best > limit):.0%}" for playing, _, best in heard if playing == PLAYING[0][0]]
        print(f"{limit:5}  {sum(false):4} {false}".ljust(40), *rates)
    for limit in (float(x) for x in sys.argv[2:]):
        print(f"\ncalls heard with the limit at {limit}:", *(f"{metres} m" for metres in METRES))
        for playing, *_ in PLAYING:
            print(" ", playing.ljust(16), *(f"{np.mean(best > limit):.0%}" for name, _, best in heard if name == playing))
