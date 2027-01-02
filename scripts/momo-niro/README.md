# How the "Momo Niro" detector is made

`crates/island-daemon/src/device/spot.rs` finds "Momo Niro" in a device's microphone with a small network
(`momo-niro.bin`, 138 KB). These scripts make that file. They are not part of a release and nothing in Island runs them.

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
python exam.py 6 @LIMIT@            # the tables below
```

Then set `CALLED` and `ALMOST` in `wake.rs` from the exam's table and run `cargo test -p island-daemon device::`.

## What it learned from, and the licences

| What | From | Licence |
|---|---|---|
| 1 in 3 examples: the name, by about 1,600 made speakers | Piper voices, speaking Indonesian sounds: `af_ZA` `bn_BD` `gu_IN` `kn_IN` `ml_IN` `mr_IN` `ne_NP` `si_LK` `ta_IN` `te_IN` `tn_ZA` (`-google-medium`), `es_AR-daniela-high` | data CC BY-SA 4.0 |
| | `en_US-libritts_r-medium` `en_GB-vctk-medium` `de_DE-mls-medium` `fr_FR-mls-medium` `nl_NL-mls-medium` `it_IT-serena-medium` `es_ES-sharvard-medium` | data CC BY |
| | `es_ES-davefx-medium` `it_IT-paola-medium` `pt_BR-faber-medium` `ro_RO-mihai-medium` (also the clip in the tests) `es_MX-ald-medium` | CC0, Unlicense |
| Phrases near the name ("Momo", "Niro", "Romo Nino", "momen ini" and some 60 more) | the same voices | as above |
| Ordinary speech, Indonesian and English | FLEURS `id_id`; LibriSpeech `dev-clean` | CC BY 4.0 |
| Music | Free Music Archive, the part free for commercial use | CC BY, CC0 and the like |
| Household and other noises | MUSAN `noise` | CC BY 4.0, public domain |
| The room | made from the level of each band at a user's desk (numbers, no sound) | |

Two voices are for the exam alone, as their licence does not allow commercial use, and nothing was learned from them:
Piper's `id_ID-news_tts-medium` (CC BY-NC-SA 4.0), and the 83 Indonesian, Javanese and Sundanese speakers of
Wikidepia's Indonesian VITS voice.
