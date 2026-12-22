# How SongGlow learned to listen

AcoustID describes a recording by 16 small numbers for every eighth of a second. They say how the notes change around that
moment, and they only come out the same if the sound is the same. A phone on a table in a café hears something else: a small
loudspeaker, the echo of the room, and people talking. So the app does not compute them from what it hears. Two networks
do the work instead.

**The listening network** (`network.py`, 1.4 million weights, 10 ms on a phone) looks at up to twelve seconds of sound and says
for every moment how likely each value of the 16 numbers is. The search then adds up how well every place in every song fits.

**The referee** (`referee.py`, four networks of 2,549 weights each, which vote) decides whether the best song is really the one
that is playing. With 70,000 songs there are over a hundred million places, and some always fit by chance. It was trained on songs that
are in no pack, once with the right song among the candidates and once without. Other parts of the same song served as
lookalikes that it has to turn down.

## The steps

| Script | What it does |
| --- | --- |
| `data.py` | fetches the music, the rooms, the noises and the voices |
| `generate.py` | makes noisy recordings of music, with the right answers |
| `train.py` | trains the listening network |
| `exam_clips.py`, `exam.py` | test it with songs and voices it has never heard, in rooms that are simulated in another way |
| `export.py` | writes it as `songnet.tflite`. Runs on GitHub: [`network.yml`](../.github/workflows/network.yml) |
| `packs.py`, `scan.cpp` | the app's own search on a computer |
| `referee.py` | makes examples for the referee, trains it, tests whole rounds of listening, and writes `referee.bin` |

It needs PyTorch, NumPy, SciPy and ffmpeg.

## How well it does

Measured with the app's own search, the packs for the US and simulated rooms: a loudspeaker, an echo, and noise or talk that is
anything from three times as loud as the music to five times quieter. How many recordings get the right name:

| | within 4.5 s | 6.5 s | 9 s | 12 s |
| --- | --- | --- | --- | --- |
| 60 songs that were kept back, put into the packs as well known as what is really played | 17 % | 46 % | 69 % | 80 % |
| 11 songs as they are in the packs: *French Exit* by TV Girl, which is in the Free Music Archive | 16 % | 45 % | 69 % | 82 % |

None of these 1,040 recordings got a wrong name. Of 5,336 recordings of songs that are in no pack, two did. One more was a
remake of a known song and got the name of the original.

## What it learned from

All of it is openly licensed. None of it is in the app or in this repository.

- Music: 3,300 clips of 30 seconds from the [Free Music Archive](https://github.com/mdeff/fma) data set, each under the
  Creative Commons license its artist chose. 60 songs were kept back for the exam.
- Rooms and noises: [RIRS_NOISES](https://www.openslr.org/28), Apache 2.0
- Voices: [LibriSpeech](https://www.openslr.org/12), CC BY 4.0
- Fingerprints of other songs to tell them from: [AcoustID](https://acoustid.org), CC BY-SA 3.0
