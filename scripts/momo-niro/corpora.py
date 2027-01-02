# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright (C) 2026 zickrian
"""corpora.py NAME: streams free speech, music or noise into one 16 kHz file (raw s16le)."""

import io
import json
import random
import sys
import tarfile
import urllib.request

import numpy as np
import soundfile
from scipy.signal import resample_poly

from sound import RATE, WORK

FLEURS = "https://huggingface.co/datasets/google/fleurs/resolve/main/data/id_id/audio/"
LIBRISPEECH = "https://www.openslr.org/resources/12/"
MUSIC = "https://huggingface.co/datasets/benjamin-paine/free-music-archive-commercial-16khz-full/resolve/main/data/"
MUSAN = "https://huggingface.co/{}datasets/FluidInference/musan/{}/main/"


def read(data):
    return soundfile.read(io.BytesIO(data), dtype="float32")


def archive(url):
    with tarfile.open(fileobj=urllib.request.urlopen(url), mode="r|gz") as files:
        for file in files:
            if file.name.endswith((".wav", ".flac")):
                yield read(files.extractfile(file).read())


def music(shard, seed, seconds=60):
    """A minute of each song."""
    import pyarrow.parquet

    path = WORK / f"music{shard}.parquet"
    urllib.request.urlretrieve(f"{MUSIC}train-{shard:05}-of-00013.parquet", path)
    chance = random.Random(seed)
    for batch in pyarrow.parquet.ParquetFile(path).iter_batches(batch_size=4, columns=["audio"]):
        for song in batch.column(0).to_pylist():
            try:
                audio, rate = read(song["bytes"])
            except soundfile.LibsndfileError:
                continue
            at = chance.randrange(max(1, len(audio) - seconds * rate))
            yield audio[at : at + seconds * rate], rate
    path.unlink()


def noise():
    paths = []
    for source in ("free-sound", "sound-bible"):
        with urllib.request.urlopen(MUSAN.format("api/", "tree") + f"noise/{source}?limit=1000") as answer:
            paths += [file["path"] for file in json.load(answer) if file["path"].endswith(".wav")]
    random.Random(1).shuffle(paths)
    for path in paths[:500]:
        yield read(urllib.request.urlopen(MUSAN.format("", "resolve") + path).read())


CORPORA = {
    "id_train": lambda: archive(FLEURS + "train.tar.gz"),
    "id_dev": lambda: archive(FLEURS + "dev.tar.gz"),
    "id_test": lambda: archive(FLEURS + "test.tar.gz"),
    "en_dev": lambda: archive(LIBRISPEECH + "dev-clean.tar.gz"),
    "en_test": lambda: archive(LIBRISPEECH + "test-clean.tar.gz"),
    "music_train": lambda: music(0, 1),
    "music_test": lambda: music(6, 2),
    "noise": noise,
}
HOURS = {"music_train": 5, "music_test": 5, "noise": 5}

name = sys.argv[1]
written = 0
with open(WORK / f"{name}.s16", "wb") as out:
    for audio, rate in CORPORA[name]():
        if audio.ndim > 1:
            audio = audio.mean(1)
        if rate != RATE:
            by = np.gcd(rate, RATE)
            audio = resample_poly(audio, RATE // by, rate // by)
        out.write((np.clip(audio, -1, 1) * 32767).astype("<i2").tobytes())
        written += len(audio)
        if written > HOURS.get(name, 9) * 3600 * RATE:
            break
print(name, round(written / 3600 / RATE, 2), "h")
