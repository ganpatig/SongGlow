"""
Makes the exam: songs the network has never heard, as a phone hears them across a room.

    python exam_clips.py <folder with m16.npy and m11.npy> <LibriSpeech test-clean.tar.gz, the beginning is enough> <exam folder>

The room is simulated in another way than for training, and the people who talk are others, so that the network cannot do
well just because it knows the exercise.
"""
import io
import os
import subprocess
import sys
import tarfile
from concurrent.futures import ProcessPoolExecutor

import numpy as np
from scipy.signal import fftconvolve, lfilter

SONGS = 60          # training leaves these out
RATE = 16000
# Seconds, music over noise in dB, people talking instead of hiss.
HOWS = [(3, 5, 0), (4, 0, 0), (6, 5, 0), (8, -5, 0), (8, -8, 0), (12, 10, 0), (12, 3, 0), (12, 0, 0), (12, -5, 0), (8, -3, 1), (12, 3, 1), (12, -3, 1), (12, -8, 1)]


def one_pole(a, hz, high):
    k = 1 - np.exp(-2 * np.pi * hz / RATE)
    low = lfilter([k], [1, k - 1], a)
    return a - low if high else low


def hear(music, snr, seed, noise=None, echo=0.45):
    """A small speaker, sparse echoes that die away within 0.45 seconds, and noise."""
    rng = np.random.default_rng(seed)
    a = one_pole(one_pole(one_pole(music, 220, True), 180, True), 5500, False)
    room = np.zeros(int(echo * RATE) + 41)
    room[0] = 1
    at = (rng.random(220) ** 1.3 * echo * RATE).astype(int) + 40
    np.add.at(room, at, rng.choice([-1, 1], 220) * 0.16 * 10 ** (-3 * at / (echo * RATE)))
    a = fftconvolve(a, room)[:len(a)]
    if noise is None:
        f = np.fft.rfftfreq(len(a), 1 / RATE)
        f[0] = f[1]
        noise = np.fft.irfft(np.fft.rfft(rng.standard_normal(len(a))) / np.sqrt(f), len(a))
    rms = lambda x: np.sqrt(np.mean(x * x)) + 1e-9
    a = a + noise * rms(a) / rms(noise) * 10 ** (-snr / 20)
    return np.clip(a / rms(a) * 1500, -32768, 32767).astype("<i2")


def song(job):
    data, out, n = job
    import torch
    from network import Codes
    torch.set_num_threads(1)
    music = np.load(data + "/m16.npy", mmap_mode="r")[n].astype(np.float64)
    clean = torch.from_numpy(np.load(data + "/m11.npy", mmap_mode="r")[n].astype(np.float32))[None]
    voices = np.load(out + "/voices.npy", mmap_mode="r")
    values = Codes()(clean, 436)[0, ::2].numpy().astype(np.uint32)
    (values << (2 * np.arange(16, dtype=np.uint32))).sum(1).astype("<u4").tofile(f"{out}/{n}.codes")
    lines = []
    for h, (seconds, snr, talk) in enumerate(HOWS):
        for j in range(2):
            length = seconds * RATE
            start = 9001 + (len(music) - length - 20000) // 2 * j + (n * 37 + h * 53) % 1500
            voice = voices[(n + j) % len(voices)].astype(np.float64) if talk else None
            if talk:
                skip = (n * 7919 + h * 104729) % (len(voice) - length)
                voice = voice[skip:skip + length]
            hear(music[start:start + length], snr, n * 100 + h * 2 + j, voice).tofile(f"{out}/{n}-{h}-{j}.s16")
            lines.append(f"{n} {h} {j} {start} {seconds} {snr} {talk}\n")
    return "".join(lines)


def main():
    data, speech, out = sys.argv[1:4]
    os.makedirs(out, exist_ok=True)
    said = {}
    try:
        with tarfile.open(speech, "r|gz") as t:
            for m in t:
                if m.name.endswith(".flac"):
                    said.setdefault(m.name.split("/")[-3], []).append(t.extractfile(m).read())
    except (EOFError, tarfile.ReadError):
        pass  # only the beginning of the file was fetched
    voices = []
    for name, parts in said.items():
        pcm = [subprocess.run(["ffmpeg", "-v", "error", "-i", "pipe:0", "-ac", "1", "-ar", str(RATE), "-f", "s16le", "-"], input=p, capture_output=True).stdout for p in parts[:12]]
        voice = np.frombuffer(b"".join(pcm), "<i2")
        if len(voice) >= 60 * RATE:
            voices.append(voice[:60 * RATE])
    np.save(out + "/voices.npy", np.stack(voices))
    print(len(voices), "voices", flush=True)
    with ProcessPoolExecutor(4) as pool:
        text = "".join(pool.map(song, [(data, out, n) for n in range(SONGS)]))
    open(out + "/clips.txt", "w", newline="\n").write(text)
    print(text.count("\n"), "clips")


if __name__ == "__main__":
    main()
