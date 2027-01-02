# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright (C) 2026 zickrian
"""hard.py PART OF: which of the speech, music and noise to learn from fools the network that `net.py` made. Make the
examples again after it, and teach it again."""

import sys

import numpy as np
import torch

from net import Net
from sound import LENGTH, RATE, WORK, Board, Corpus, hear, place

MINUTE = 60 * RATE
part, of = int(sys.argv[1]), int(sys.argv[2])
net = Net()
net.load_state_dict(torch.load(WORK / "net.pt"))
net.eval()
random, board, found = np.random.default_rng(part), Board(), []
minutes = [sound[at : at + MINUTE] for name in ("id_train", "en_dev", "music_train", "noise") for sound in Corpus(name).parts for at in range(0, len(sound) - MINUTE, MINUTE)]
for sound in minutes[part::of]:
    sound = np.asarray(sound, "float32")
    loud = np.exp(random.uniform(np.log(80), np.log(900)))
    heard = place(random, sound, random.uniform(0.3, 1.5), loud, 0)[:MINUTE] + board.room(random, MINUTE)
    with torch.no_grad():
        scores = net(torch.tensor(hear(board.sends(random, heard))[None]))[0].numpy()
    while scores.max() > 0:
        at = int(scores.argmax())
        scores[max(0, at - 100) : at + 100] = -99
        start = min(max(at * 320 - int(2.4 * RATE), 0), MINUTE - LENGTH)
        found.append(sound[start : start + LENGTH].astype("<i2"))
np.save(WORK / f"hard_{part}.npy", np.array(found, "<i2").reshape(-1, LENGTH))
print(part, len(found), "sounds")
