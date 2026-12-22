"""
Collects the sound the network learns from. All of it is openly licensed.

    python data.py <folder>

  - 3,300 random clips of 30 seconds from the Free Music Archive (https://github.com/mdeff/fma, Creative Commons)
  - noises, echoes of real rooms and simulated ones (https://www.openslr.org/28, Apache 2.0)
  - 40 people reading, from LibriSpeech dev-clean (https://www.openslr.org/12, CC BY 4.0)
  - fingerprints of about 10,000 recordings from one of AcoustID's daily files (https://acoustid.org/database, CC BY-SA 3.0)

Needs ffmpeg. Fetches about 4 GB and leaves a few arrays: m16.npy and m11.npy (music at 16,000 and 11,025 Hz) for the listening
network, more16.npy and more11.npy for the referee, noise.npy, rir.npy (echoes), speech.npy and strangers.bin (for each
recording the number of values, then the values).
"""
import bz2
import gzip
import io
import json
import os
import random
import struct
import subprocess
import sys
import tarfile
import time
import urllib.request
import wave
import zlib
from concurrent.futures import ThreadPoolExecutor

import numpy as np
from scipy.signal import resample_poly

MUSIC = ("https://os.unil.cloud.switch.ch/fma/fma_small.zip", 7679594875)
ROOMS = ("https://www.openslr.org/resources/28/rirs_noises.zip", 1311166223)
SPEECH = "https://www.openslr.org/resources/12/dev-clean.tar.gz"
STRANGERS = "https://data.acoustid.org/2026/2026-11/2026-11-12-fingerprint-update.jsonl.gz"
AGENT = {"User-Agent": "song-pack-builder"}


def piece(url, first, last):
    error = None
    for k in range(5):
        try:
            with urllib.request.urlopen(urllib.request.Request(url, headers={**AGENT, "Range": f"bytes={first}-{last}"}), timeout=60) as f:
                got = f.read()
                if len(got) == last - first + 1:
                    return got
        except OSError as e:
            error = e
        time.sleep(1.5 * (k + 1))
    raise RuntimeError(f"bytes {first} to {last} of {url}: {error}")


def listing(url, size):
    """What is in a zip on a web server: name, offset, packed size and method of every file. Only its last part is fetched."""
    end = piece(url, size - 66000, size - 1)
    i = end.rfind(b"PK\x05\x06")
    count, length, start = struct.unpack("<HII", end[i + 10:i + 20])
    if start == 0xffffffff or count == 0xffff:
        i = end.rfind(b"PK\x06\x06")
        count, length, start = struct.unpack("<QQQ", end[i + 32:i + 56])
    index = b"".join(piece(url, o, min(o + (8 << 20), start + length) - 1) for o in range(start, start + length, 8 << 20))
    p, out = 0, []
    while index[p:p + 4] == b"PK\x01\x02":
        method, = struct.unpack("<H", index[p + 10:p + 12])
        packed, plain = struct.unpack("<II", index[p + 20:p + 28])
        name_size, extra_size, comment_size = struct.unpack("<HHH", index[p + 28:p + 34])
        offset, = struct.unpack("<I", index[p + 42:p + 46])
        name = index[p + 46:p + 46 + name_size].decode("utf-8", "replace")
        extra, q = index[p + 46 + name_size:p + 46 + name_size + extra_size], 0
        while q + 4 <= len(extra):
            kind, n = struct.unpack("<HH", extra[q:q + 4])
            if kind == 1:  # large files have their real numbers here
                big = list(struct.unpack("<%dQ" % (n // 8), extra[q + 4:q + 4 + n // 8 * 8]))
                if plain == 0xffffffff: plain = big.pop(0)
                if packed == 0xffffffff: packed = big.pop(0)
                if offset == 0xffffffff: offset = big.pop(0)
            q += 4 + n
        out.append((name, offset, packed, method))
        p += 46 + name_size + extra_size + comment_size
    return out


def unzip(url, entries):
    """Name and content of entries that lie next to each other in the zip."""
    first, last = entries[0], entries[-1]
    data = piece(url, first[1], last[1] + last[2] + 600 + len(last[0].encode()))
    for name, offset, packed, method in entries:
        o = offset - first[1]
        name_size, extra_size = struct.unpack("<HH", data[o + 26:o + 30])
        raw = data[o + 30 + name_size + extra_size:][:packed]
        yield name, raw if method == 0 else bz2.decompress(raw) if method == 12 else zlib.decompress(raw, -15)


def decode(data):
    done = subprocess.run(["ffmpeg", "-v", "error", "-i", "pipe:0", "-ac", "1", "-ar", "16000", "-f", "s16le", "pipe:1"], input=data, capture_output=True)
    return np.frombuffer(done.stdout, "<i2")


def music(folder):
    clips = [e for e in listing(*MUSIC) if e[0].endswith(".mp3")]
    random.Random(5).shuffle(clips)

    def one(entry):
        a = decode(next(unzip(MUSIC[0], [entry]))[1])[:476160]  # a whole number of 640-sample steps
        if len(a) < 476160 or np.abs(a).mean() < 60:
            return None
        return a, np.clip(resample_poly(a.astype(np.float32), 441, 640), -32768, 32767).astype("<i2")[:328104]

    for name, some in ("m", clips[:2200]), ("more", clips[2200:3300]):
        with ThreadPoolExecutor(8) as pool:
            got = [x for x in pool.map(one, some) if x]
        np.save(f"{folder}/{name}16.npy", np.stack([x[0] for x in got]))
        np.save(f"{folder}/{name}11.npy", np.stack([x[1] for x in got]))
        print(len(got), "music clips", flush=True)


def sound(data):
    with wave.open(io.BytesIO(data)) as w:
        if w.getframerate() != 16000 or w.getsampwidth() != 2:
            return None
        return np.frombuffer(w.readframes(w.getnframes()), "<i2").reshape(-1, w.getnchannels())[:, 0].astype(np.float32)


def neighbours(entries, most=12 << 20):
    """Groups of files that can be fetched in one go."""
    group = []
    for e in sorted(entries, key=lambda e: e[1]):
        if group and (e[1] - group[-1][1] - group[-1][2] > 200000 or e[1] + e[2] - group[0][1] > most):
            yield group
            group = []
        group.append(e)
    if group:
        yield group


def rooms(folder):
    files = [e for e in listing(*ROOMS) if e[0].endswith(".wav")]
    def of(kind): return [e for e in files if kind in e[0]]
    simulated = sorted(of("simulated_rirs"), key=lambda e: e[1])
    some = [simulated[i:i + 60] for i in range(0, len(simulated) - 60, len(simulated) // 30)]
    groups = list(neighbours(of("pointsource_noises"))) + list(neighbours(of("real_rirs_isotropic_noises"))) + some
    echoes, noises = [], []
    with ThreadPoolExecutor(4) as pool:
        for got in pool.map(lambda g: list(unzip(ROOMS[0], g)), groups):
            for name, data in got:
                a = sound(data)
                if a is None:
                    continue
                if "noise" in name.lower().split("rirs_isotropic_noises")[-1].split("rirs_noises/")[-1]:
                    a = a - a.mean()
                    loud = np.sqrt((a ** 2).mean())
                    if len(a) >= 8000 and loud >= 20:
                        a = np.tile(a, int(np.ceil(224000 / len(a))))[:224000]
                        noises.append(np.clip(a / loud * 2500, -32768, 32767).astype("<i2"))
                else:
                    a = a[max(0, int(np.abs(a).argmax()) - 8):][:16000]
                    echoes.append(np.pad(a, (0, 16000 - len(a))) / np.sqrt((a ** 2).sum()))
    np.save(folder + "/rir.npy", np.stack(echoes).astype(np.float32))
    np.save(folder + "/noise.npy", np.stack(noises))
    print(len(echoes), "rooms,", len(noises), "noises", flush=True)


def speech(folder):
    said = {}
    with urllib.request.urlopen(urllib.request.Request(SPEECH, headers=AGENT)) as f, tarfile.open(fileobj=f, mode="r|gz") as t:
        for m in t:
            if m.name.endswith(".flac"):
                parts = said.setdefault(m.name.split("/")[-3], [])
                if len(parts) < 50:
                    parts.append(t.extractfile(m).read())
    with ThreadPoolExecutor(8) as pool:
        people = [np.concatenate(list(pool.map(decode, parts))).astype(np.float32) for parts in said.values()]
    n = min(map(len, people))
    np.save(folder + "/speech.npy", np.stack([np.clip(a * 2500 / np.sqrt((a ** 2).mean()), -32768, 32767).astype("<i2")[:n] for a in people]))
    print(len(people), "people reading", flush=True)


def strangers(folder):
    out, seen = [], set()
    with urllib.request.urlopen(urllib.request.Request(STRANGERS, headers=AGENT)) as f, gzip.open(f) as lines:
        for line in lines:
            values = json.loads(line).get("fingerprint") or []
            values = values[:960]
            if len(values) >= 600 and tuple(values[200:204]) not in seen:  # many people send in the same recording
                seen.add(tuple(values[200:204]))
                out.append(np.array([len(values)] + values, dtype=np.int64).astype("<u4"))
    np.concatenate(out).tofile(folder + "/strangers.bin")
    print(len(out), "fingerprints", flush=True)


if __name__ == "__main__":
    os.makedirs(sys.argv[1], exist_ok=True)
    for part in (music, rooms, speech, strangers):
        part(sys.argv[1])
