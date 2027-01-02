# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright (C) 2026 zickrian
"""What a device would send: a voice at a distance in a room, the room's noise and what plays in it, through a small
microphone and the firmware's own ADPCM; and the bands in which `spot.rs` hears it."""

import ctypes
import os
import subprocess
from pathlib import Path

import numpy as np
import scipy.fft
from scipy.signal import fftconvolve, lfilter, resample

RATE = 16_000
LENGTH = 51_200  # 3.2 s, the length of one example
WORK = Path(os.environ.get("MOMO_WORK", Path.home() / ".cache/momo-niro"))
ADPCM = Path(__file__).parents[2] / "firmware/niro-device/main/adpcm.c"
TRIP = """
#include "%s"
void trip(int16_t *pcm, int n) {
    adpcm_t state = {0, 0};
    uint8_t frame[163];
    for (int i = 0; i + 320 <= n; i += 320) {
        adpcm_encode(&state, pcm + i, 320, frame);
        adpcm_decode(frame, 163, pcm + i, 320);
    }
}
"""


def codec():
    library = WORK / "adpcm.so"
    if not library.exists():
        part = library.with_suffix(f".{os.getpid()}")
        subprocess.run(["cc", "-O2", "-shared", "-fPIC", "-xc", "-", "-o", part], input=(TRIP % ADPCM).encode(), check=True)
        part.rename(library)
    return ctypes.CDLL(str(library))


def noise(seconds=600, seed=4):
    """A quiet room with a fan as a device's microphone had it: made from the level of each band (numbers only), rising and
    falling as they did. No sound of a real room is in it."""
    random = np.random.default_rng(seed)
    n = RATE * seconds
    t = np.arange(n) / RATE
    f = np.fft.rfftfreq(n, 1 / RATE)
    out = np.zeros(n)
    for low, high, least, most in ((20, 125, 53, 110), (125, 275, 43, 70), (275, 1025, 50, 54), (1025, 4025, 46, 53), (4025, 7999, 11, 12)):
        band = np.fft.rfft(random.normal(size=n))
        shape = np.zeros_like(f)
        inside = (f >= low) & (f < high)
        shape[inside] = 1 / np.sqrt(f[inside])
        x = np.fft.irfft(band * shape, n)
        steps = np.arange(0, seconds + 1, 4)
        level = least + (most - least) * np.clip(random.beta(1.2, 3, len(steps)) * 1.3, 0, 1)
        out += x / x.std() * np.interp(t, steps, level)
    return out.astype("float32")


def level(sound):
    """The level (RMS) of the louder half of its 20 ms frames."""
    frames = sound[: len(sound) // 320 * 320].reshape(-1, 320)
    power = np.sort((frames * frames).mean(1))
    return float(np.sqrt(power[len(power) // 2 :].mean())) if len(power) else 1.0


def echo(random, metres):
    """The way from the mouth to the microphone: the voice itself, a few early reflections and a tail of 0.15 to 0.6 s."""
    seconds = random.uniform(0.15, 0.6)
    n = int(seconds * RATE)
    tail = random.standard_normal(n).astype("float32") * np.exp(-6.9 * np.arange(n) / n).astype("float32")
    tail[: int(0.002 * RATE)] = 0
    for _ in range(random.integers(2, 7)):
        tail[random.integers(20, 500)] += random.choice([-1, 1]) * random.uniform(1, 4)
    tail *= (metres / random.uniform(0.6, 1.3)) / np.sqrt((tail * tail).sum())
    tail[0] = 1
    return tail


def microphone(random, sound, most=5):
    """A smooth response nobody knows, up to `most` dB either way, with both ends of the band falling off."""
    f = np.fft.rfftfreq(len(sound), 1 / RATE)
    points = np.array([50, 120, 300, 700, 1500, 3000, 5000, 8000])
    gain = np.interp(np.log(f + 1), np.log(points), random.uniform(-most, most, len(points)))
    gain -= np.clip((random.uniform(60, 250) - f) / 20, 0, 20) + np.clip((f - random.uniform(4500, 9000)) / 200, 0, 20)
    return scipy.fft.irfft(scipy.fft.rfft(sound) * 10 ** (gain / 20).astype("float32"), len(sound)).astype("float32")


def warp(random, sound):
    """Another throat: pitch, formants and speed move together."""
    return resample(sound, int(len(sound) * random.uniform(0.85, 1.18))).astype("float32")


def place(random, sound, metres, loud=None, tail=0.15):
    """`sound` from `metres` away: as loud as a voice is there (165 at 1 m, give or take 3 dB), or `loud`."""
    sound = np.concatenate([sound, np.zeros(int(tail * RATE), "float32")])
    own = level(sound)
    heard = fftconvolve(sound, echo(random, metres))[: len(sound)].astype("float32")
    return heard * ((165 / metres * 10 ** (random.normal(0, 3) / 20) if loud is None else loud) / max(own, 1))


class Board:
    def __init__(self):
        self.codec = codec()
        self.noise = noise()

    def room(self, random, n, db=(-6, 4)):
        at = random.integers(0, len(self.noise) - n)
        return self.noise[at : at + n] * 10 ** (random.uniform(*db) / 20)

    def sends(self, random, sound):
        pcm = np.clip(np.round(microphone(random, sound)), -32768, 32767).astype("<i2").copy()
        self.codec.trip(pcm.ctypes.data_as(ctypes.POINTER(ctypes.c_int16)), len(pcm))
        return pcm


class Corpus:
    """Long recordings of speech, music or noise, to cut from."""

    def __init__(self, *names):
        self.parts = [np.memmap(WORK / f"{name}.s16", "<i2", "r") for name in names]
        sizes = np.array([len(part) for part in self.parts], float)
        self.share = sizes / sizes.sum()

    def cut(self, random, n):
        part = self.parts[random.choice(len(self.parts), p=self.share)]
        at = random.integers(0, len(part) - n)
        return np.asarray(part[at : at + n], "float32")


def kept(voice, speaker):
    """Whether this speaker, one in ten, is kept apart to check with and never learned from."""
    return (speaker * 7919 + len(voice)) % 10 == 0


class Voices:
    """Every made "Momo Niro" and every other phrase: of the speakers kept apart, or of all the others and the mixed ones."""

    def __init__(self, checking=False, only=None):
        self.names, self.others = [], []
        for path in [WORK / f"say_{only}.npz"] if only else sorted([*WORK.glob("say_*.npz"), *WORK.glob("mix_*.npz")]):
            kind, voice = path.stem.split("_", 1)
            if voice.startswith("id_ID") and not only or kind == "mix" and checking:
                continue
            said = np.load(path)
            for what, into in (("name", self.names), ("other", self.others)):
                ends = np.cumsum(said[f"{what}_lengths"])
                for start, end, speaker in zip(ends - said[f"{what}_lengths"], ends, said[f"{what}_speakers"]):
                    if only or kind == "mix" or kept(voice, int(speaker)) == checking:
                        into.append(said[what][start:end])

    @staticmethod
    def one(random, clips):
        return clips[random.integers(len(clips))].astype("float32")


def bank(bands=40, low=100, high=7000):
    mel = lambda f: 2595 * np.log10(1 + f / 700)
    edges = 700 * (10 ** (np.linspace(mel(low), mel(high), bands + 2) / 2595) - 1)
    f = np.fft.rfftfreq(512, 1 / RATE)
    rows = [np.clip(np.minimum((f - a) / (b - a), (c - f) / (c - b)), 0, None) for a, b, c in zip(edges, edges[1:], edges[2:])]
    return np.stack(rows).astype("float32")


BANK = bank()
WINDOW = np.hanning(401)[:400].astype("float32")
FOLLOW = 0.025


def hear(sound):
    """25 ms every 10 ms in 40 bands, each against its own level of late (PCEN): a voice from afar then looks like one from
    close by, and a steady noise like none. In steps of 1/64, as bytes."""
    frames = np.lib.stride_tricks.sliding_window_view(np.asarray(sound, "float32"), 400, axis=-1)[..., ::160, :] * WINDOW
    power = (np.abs(scipy.fft.rfft(frames, 512)) ** 2).astype("float32") @ BANK.T
    start = (1 - FOLLOW) * power[..., :50, :].mean(-2, keepdims=True)
    follow = lfilter([FOLLOW], [1, FOLLOW - 1], power, axis=-2, zi=start)[0]
    return np.clip(((power / (1000 + follow) ** 0.98 + 2) ** 0.5 - 2**0.5) * 64, 0, 255).astype("u1")
