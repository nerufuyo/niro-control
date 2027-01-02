# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright (C) 2026 zickrian
"""voices.py VOICE: "Momo Niro" and phrases near it, in Indonesian sounds, by every speaker of a Piper voice."""

import collections
import random
import sys
import zlib

import numpy as np
from piper import PiperVoice, SynthesisConfig
from piper.phonemize_espeak import EspeakPhonemizer
from scipy.signal import resample_poly

from sound import RATE, WORK

NAMES = ["Momo Niro"] * 6 + ["Momo, Niro"]
OTHERS = """Momo|Niro|Momo Momo|Niro Niro|momen ini|pada momen itu|mau minum ya|nomor lima|Romo Nino|Mama Nina|Mama Niko|Momo Niko
Momo Nina|Mimi Niro|Mas Nino|monitor|mono|domino|Moro|minimal|memo ini|memori|kamu di mana|semua ini|mau ke mana|nona manis
Momo di mana|halo Momo|halo Niro|om Niro|mbak Niro|Niro Momo|motor baru|moral nilai|bolo niro|toko biru|foto diri|lokomotif
ekonomi|monolog|tomo hiro|Romo biro|nomo nilo|polo giro|coba lihat|jam berapa sekarang|putar musik|terima kasih|Momo mirip
Mono Nero|Dodo Niro|Momo nih|Momo niru|mau niru|sama Nino|dokter|horor|mohon maaf|momok|moho biru|no mor|ini ro|Nemo|emoji
promo ini|promo di sini|demo ini|kosmo niro""".replace("\n", "|").split("|")
# What a voice of another language has for an Indonesian sound, the closest first.
CLOSE = {
    "r": "rɾɹʁʀɽ", "ɾ": "ɾrɹʁ", "o": "oɔɒɵ", "ɔ": "ɔoɒ", "i": "iɪ", "ɪ": "ɪi", "a": "aɑɐæʌ", "ɑ": "ɑaɐ", "e": "eɛ", "ɛ": "ɛe",
    "ə": "əɐɜʌa", "u": "uʊ", "ʊ": "ʊu", "ŋ": "ŋn", "w": "wvʋ", "h": "hɦx", "d": "dɖ", "t": "tʈ", "ɡ": "ɡg", "x": "xhk",
}  # fmt: skip

name = sys.argv[1]
voice = PiperVoice.load(WORK / f"voices/{name}.onnx")
espeak = EspeakPhonemizer()
chance = random.Random(zlib.crc32(name.encode()))
config = voice.config
numbers = " , ".join(map(str, range(1, 1300, 7)))
used = collections.Counter(sound for sentence in espeak.phonemize(config.espeak_voice, numbers) for sound in sentence)


def fit(sound):
    if sound in " ,.?ˈˌ":
        return sound
    return next((other for other in CLOSE.get(sound, sound) if used[other]), sound if sound in config.phoneme_id_map else None)


def say(text, speaker):
    sounds = [fitted for sentence in espeak.phonemize("id", text) for fitted in map(fit, sentence) if fitted]
    if chance.random() < 0.35:
        sounds = [sound for sound in sounds if sound not in "ˈˌ"]
    if chance.random() < 0.15:
        sounds = [sound for sound in sounds if sound != " "]
    if used["ː"] > 40 and chance.random() < 0.6:
        sounds = [part for sound in sounds for part in ((sound, "ː") if sound in "oi" else (sound,))]
    how = SynthesisConfig(
        speaker_id=speaker,
        length_scale=chance.uniform(0.75, 1.5) * config.length_scale,
        noise_scale=chance.uniform(0.4, 0.9),
        noise_w_scale=chance.uniform(0.4, 1.1),
    )
    audio = voice.phoneme_ids_to_audio(voice.phonemes_to_ids(sounds), how)
    audio = (audio[0] if isinstance(audio, tuple) else audio).astype("float32").ravel()
    audio = resample_poly(audio, RATE // 100, config.sample_rate // 100).astype("float32")
    loud = np.sqrt(np.convolve(audio * audio, np.ones(160) / 160, "same"))
    heard = np.where(loud > loud.max() * 0.03)[0]
    if not len(heard):
        return None
    audio = audio[heard[0] : heard[-1] + 1]
    return (audio / max(np.abs(audio).max(), 1e-6) * 30000).astype("<i2")


speakers = config.num_speakers
# A voice of one speaker says it 60 times, one of many less often each.
times = {"en_US-libritts_r-medium": 5, "de_DE-mls-medium": 6, "fr_FR-mls-medium": 6, "en_GB-vctk-medium": 10}
each = times.get(name, 60 if speakers == 1 else 24)
made = {"name": [], "other": []}
for speaker in range(speakers):
    for _ in range(each):
        for kind, texts, longest in (("name", NAMES, 2.0), ("other", OTHERS, 2.5)):
            audio = say(chance.choice(texts), speaker if speakers > 1 else None)
            if audio is not None and 0.25 * RATE < len(audio) < longest * RATE:
                made[kind].append((speaker, audio))
out = {}
for kind, clips in made.items():
    out[kind] = np.concatenate([audio for _, audio in clips])
    out[f"{kind}_lengths"] = [len(audio) for _, audio in clips]
    out[f"{kind}_speakers"] = [speaker for speaker, _ in clips]
np.savez(WORK / f"say_{name}.npz", **out)
print(name, speakers, "speakers,", len(made["name"]), "names,", len(made["other"]), "others")
