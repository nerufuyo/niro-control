# How the "Momo Niro" detector is made

`crates/island-daemon/src/device/spot.rs` finds "Momo Niro" in a device's microphone with a small network
(`momo-niro.bin`, 138 KB). These scripts are the tidied form of the ones that made that file. They are not part of a release and nothing in Island runs them.

No recording of a user is in it. It learned from made voices, free speech and free music, put into a made room and sent
through the microphone's response and the firmware's own ADPCM.

## Run it

Needs about 10 GB, and an hour or two on a desktop without a graphics card.

```sh
python3.12 -m venv ~/.cache/momo-niro/venv && . ~/.cache/momo-niro/venv/bin/activate
pip install piper-tts torch numpy scipy soundfile pyarrow
export MOMO_WORK=~/.cache/momo-niro OMP_NUM_THREADS=1 OPENBLAS_NUM_THREADS=1

# Each voice of the table below (.onnx and .onnx.json) from huggingface.co/rhasspy/piper-voices goes in $MOMO_WORK/voices.
for voice in "$MOMO_WORK"/voices/*.onnx; do python voices.py "$(basename "$voice" .onnx)"; done
for name in id_train id_dev id_test en_dev en_test music_train music_test noise; do python corpora.py $name; done
(seq 0 1 | sed 's/^/check /'; seq 0 47 | sed 's/^/learn /') | xargs -P 8 -L 1 python examples.py
OMP_NUM_THREADS=5 python net.py     # writes momo-niro.bin
python exam.py 6 4.0                # tables like those below
seq 0 5 | xargs -P 6 -I{} python hard.py {} 6   # what fools it; then examples.py and net.py once more
```

Then set `CALLED` and `ALMOST` in `wake.rs` from the exam's table and run `cargo test -p island-daemon device::`.

## What it learned from, and the licences

| What | From | Licence |
|---|---|---|
| 1 in 3 examples: the name, by about 1,600 made speakers and 7,000 mixed from two of them | Piper voices, speaking Indonesian sounds: `af_ZA` `bn_BD` `gu_IN` `kn_IN` `ml_IN` `mr_IN` `ne_NP` `si_LK` `ta_IN` `te_IN` `tn_ZA` (`-google-medium`), `es_AR-daniela-high` | data CC BY-SA 4.0 |
| | `en_US-libritts_r-medium` `en_GB-vctk-medium` `de_DE-mls-medium` `fr_FR-mls-medium` `nl_NL-mls-medium` `it_IT-serena-medium` `es_ES-sharvard-medium` | data CC BY |
| | `es_ES-davefx-medium` `it_IT-paola-medium` `pt_BR-faber-medium` `ro_RO-mihai-medium` (also the clip in the tests) `es_MX-ald-medium` | CC0, Unlicense |
| Phrases near the name ("Momo", "Niro", "Romo Nino", "momen ini" and some 60 more) | the same voices | as above |
| Ordinary speech, Indonesian and English | FLEURS `id_id`; LibriSpeech `dev-clean` | CC BY 4.0 |
| Music | Free Music Archive, the part whose licences allow commercial use | CC BY, CC BY-SA, CC0 |
| Household and other noises | MUSAN `noise` | CC BY 4.0, public domain |
| The room | made from the level of each band at a user's desk (numbers, no sound) | |

Two voices are for the exam alone, as their licence does not allow commercial use, and nothing was learned from them:
Piper's `id_ID-news_tts-medium` (CC BY-NC-SA 4.0), and the 83 Indonesian, Javanese and Sundanese speakers of
Wikidepia's Indonesian VITS voice.

## What was compared

All three look at a sliding window and never wait for quiet. Made voices none of them learned from, in a made room with
the noise of a user's desk; a normal voice is taken to come in at a level of 165 from 1 m. The limit of each is set so
that it wakes 6 times in 12.8 hours of speech (Indonesian 2.4 h, English 5.4 h) and music (5 h) without a pause.

Calls heard at 0.2 / 0.5 / 1 m:

| | 83 Indonesian voices, quiet room | the same, music at 150 | a news voice, quiet room | size |
|---|---|---|---|---|
| **The small network, all its own (used)** | 86 / 82 / 65 % | 77 / 60 / 26 % | 100 / 100 / 98 % | 35,329 numbers |
| Google's speech embedding (Apache-2.0) and a small trained head | 96 / 86 / 70 % | 90 / 63 / 32 % | 100 / 100 / 95 % | 330,000 and 44,000 numbers |
| No training: likeness to 10 clips of the same voice, on those embeddings | not tried | not tried | 100 / 100 / 88 % | 330,000 numbers |

The embedding hears a few more of the voices. The small network was taken because it needs no other runtime and no
weights of somebody else, and is as good on a clear voice.

Chosen: a call is 4.0 or more, almost one is 2.5 or more.

| limit | false wakes in 12.8 h (Indonesian, English, music) | 83 voices at 0.2 / 0.5 / 1 m |
|---|---|---|
| 2.5 | 79 (5, 36, 38) | 95 / 95 / 85 % |
| 3.0 | 48 (2, 23, 23) | 93 / 91 / 80 % |
| 3.5 | 19 (0, 11, 8) | 90 / 89 / 75 % |
| **4.0** | 9 (0, 6, 3) | 88 / 86 / 68 % |
| 4.5 | 5 (0, 5, 0) | 86 / 79 / 63 % |
| 5.0 | 3 (0, 3, 0) | 82 / 73 / 57 % |

**Limits.** Every voice here is made. What a real voice, a real room and the real microphone do to it is what
`island-daemon --momo record` is for. With something playing as loud as the voice, half the calls or more are missed.
