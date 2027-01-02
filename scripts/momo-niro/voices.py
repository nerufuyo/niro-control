# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright (C) 2026 zickrian
"""voices.py VOICE: "Momo Niro" and phrases near it, in Indonesian sounds, by every speaker of a Piper voice, and by as many
again and more that are mixed from two of them."""

import collections
import random
import sys
import zlib

import numpy as np
import onnx
import onnxruntime
from onnx import numpy_helper
from piper import PiperVoice, SynthesisConfig
from piper.phonemize_espeak import EspeakPhonemizer
from scipy.signal import resample_poly

from sound import RATE, WORK, kept

NAMES = ["Momo Niro"] * 6 + ["Momo, Niro"]
# Nothing closer than these ("Momo Niko", "Mono Nero"): to tell those apart costs calls, and nobody says them.
OTHERS = """Momo|Niro|Momo Momo|Niro Niro|momen ini|pada momen itu|mau minum ya|nomor lima|Romo Nino|Mama Nina|Mama Niko
Mimi Niro|Mas Nino|monitor|mono|domino|Moro|minimal|memo ini|memori|kamu di mana|semua ini|mau ke mana|nona manis
Momo di mana|halo Momo|halo Niro|om Niro|mbak Niro|Niro Momo|motor baru|moral nilai|toko biru|foto diri|lokomotif|ekonomi
monolog|coba lihat|jam berapa sekarang|putar musik|terima kasih|sama Nino|dokter|horor|mohon maaf|momok|no mor|ini ro|Nemo
emoji|promo ini|promo di sini|demo ini|Momo siapa|Momo sini|Niro apa|Niro sini|nomor dua|kimono|zero|euro|giro|biro jasa|Jiro
nol nol|oh no|kok gitu|boleh minta|mana minumnya|lima ribu|itu dia|mimo|mama|tidak mau|bukan itu|mulai dari nol
""".strip().replace("\n", "|").split("|")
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




def fit(sound, other):
    if sound in " ,.?ˈˌ":
        return sound
    known = [close for close in CLOSE.get(sound, sound) if used[close]]
    return known[min(other, len(known) - 1)] if known else sound if sound in config.phoneme_id_map else None


def sounds(text, is_name):
    """The sounds of a text, each time said a little differently: stress, a pause, long vowels, another r or o."""
    said = [sound for sentence in espeak.phonemize("id", text) for sound in sentence]
    other = {sound: chance.random() < 0.3 for sound in "roiaeɛɔ"}
    said = [fitted for sound in said if (fitted := fit(sound, other.get(sound, 0)))]
    stress = chance.random()
    if stress < 0.3:
        said = [sound for sound in said if sound not in "ˈˌ"]
    elif stress < 0.55 and is_name:  # on the last syllable, as when calling somebody
        words = "".join(sound for sound in said if sound not in "ˈˌ").split(" ")
        said = list(" ".join(word[:-2] + "ˈ" + word[-2:] if len(word) > 3 and word[-1] != "," else word for word in words))
    if chance.random() < 0.15:
        said = [sound for sound in said if sound != " "]
    long = chance.random()
    if used["ː"] > 40 and long < 0.6:
        vowels = [i for i, sound in enumerate(said) if sound in "oɔɒɵiɪ"]
        long = vowels if long < 0.3 else vowels[-1:]
        said = [part for i, sound in enumerate(said) for part in ((sound, "ː") if i in long else (sound,))]
    return said


def speak(said, speaker, pace):
    how = SynthesisConfig(
        speaker_id=speaker,
        length_scale=pace * config.length_scale,
        noise_scale=chance.uniform(0.3, 0.9),
        noise_w_scale=chance.uniform(0.3, 1.1),
    )
    audio = voice.phoneme_ids_to_audio(voice.phonemes_to_ids(said), how)
    audio = (audio[0] if isinstance(audio, tuple) else audio).astype("float32").ravel()
    audio = resample_poly(audio, RATE // 100, config.sample_rate // 100).astype("float32")
    loud = np.sqrt(np.convolve(audio * audio, np.ones(160) / 160, "same"))
    heard = np.where(loud > loud.max() * 0.03)[0]
    return audio[heard[0] : heard[-1] + 1]


def say(text, speaker, is_name):
    pace = np.exp(chance.uniform(np.log(0.7), np.log(1.7)))
    if is_name and chance.random() < 0.15:  # two words with a pause between them
        first, last = (speak(sounds(word, True), speaker, pace) for word in ("Momo", "Niro"))
        last = last * np.sqrt((first * first).mean() / max((last * last).mean(), 1e-9)) * chance.uniform(0.7, 1.2)
        audio = np.concatenate([first, np.zeros(int(chance.uniform(0.02, 0.45) * RATE), "float32"), last])
    else:
        audio = speak(sounds(text, is_name), speaker, pace)
    return (audio / max(np.abs(audio).max(), 1e-6) * 30000).astype("<i2")


def save(kind, speakers, names, others):
    made = {"name": [], "other": []}
    for speaker in range(speakers):
        for what, texts, times, longest in (("name", NAMES, names, 2.1), ("other", OTHERS, others, 2.5)):
            for _ in range(times):
                audio = say(chance.choice(texts), speaker if config.num_speakers > 1 else None, what == "name")
                if (0.35 if what == "name" else 0.1) * RATE < len(audio) < longest * RATE:
                    made[what].append((speaker, audio))
    out = {}
    for what, clips in made.items():
        out[what] = np.concatenate([audio for _, audio in clips])
        out[f"{what}_lengths"] = [len(audio) for _, audio in clips]
        out[f"{what}_speakers"] = [speaker for speaker, _ in clips]
    np.savez(WORK / f"{kind}_{name}.npz", **out)
    print(kind, name, speakers, "speakers,", len(made["name"]), "names,", len(made["other"]), "others", flush=True)


def mix(count):
    """Puts `count` speakers mixed from two of its own in the voice's table. Those kept apart for checking are in none."""
    model = onnx.load(WORK / f"voices/{name}.onnx")
    table = next(part for part in model.graph.initializer if part.name == "emb_g.weight")
    own = numpy_helper.to_array(table)
    learn = [i for i in range(len(own)) if not kept(name, i)] or [0]
    random = np.random.default_rng(zlib.crc32(name.encode()))
    pairs, share = own[random.choice(learn, (count, 2))], random.uniform(-0.15, 1.15, (count, 1))
    table.CopyFrom(numpy_helper.from_array((pairs[:, 0] * (1 - share) + pairs[:, 1] * share).astype("float32"), "emb_g.weight"))
    voice.session = onnxruntime.InferenceSession(model.SerializeToString(), providers=["CPUExecutionProvider"])


speakers = config.num_speakers
# A voice of one speaker says it 60 times, one of many less often each.
each = {"en_US-libritts_r-medium": 5, "de_DE-mls-medium": 6, "fr_FR-mls-medium": 6, "en_GB-vctk-medium": 10}
each = each.get(name, 60 if speakers == 1 else 24)
save("say", speakers, each, each)
# The Indonesian news voice may not be used in what is given on (CC BY-NC-SA): it is for the exam alone.
if speakers > 1 and not name.startswith("id_ID"):
    count = {"en_US-libritts_r-medium": 1500, "en_GB-vctk-medium": 700}.get(name, 400)
    mix(count)
    save("mix", count, 2, 1)
