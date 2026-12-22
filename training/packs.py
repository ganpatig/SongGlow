"""Song packs on this computer: the app's search (SongSearch.kt), and small packs of one's own."""
import ctypes
import os
import struct

import numpy as np

MAGIC, VERSION = 0x4b504753, 2
PHASES, CLOSELY = 8, 256

_here = os.path.dirname(os.path.abspath(__file__))
_scan = ctypes.CDLL(os.path.join(_here, "scan.dll" if os.name == "nt" else "scan.so"))


def _at(array):
    return None if array is None else array.ctypes.data_as(ctypes.c_void_p)


class Pack:
    def __init__(self, path):
        d = self.data = np.memmap(path, np.uint8, "r")
        head = struct.unpack("<9i", bytes(d[:36]))
        assert head[0] == MAGIC and head[1] == VERSION and head[8] == len(d)
        self.songs, self.items = head[2], head[3]
        self.starts = np.array(d[head[4]:head[4] + 4 * (self.songs + 1)]).view("<u4")
        self.codes = np.array(d[head[5]:head[5] + 4 * self.items])
        self.names = np.array(d[head[6]:head[6] + 4 * (self.songs + 1)]).view("<i4")
        self.texts = head[6] + 4 * (self.songs + 1)
        self.keys = np.array(d[head[7]:head[7] + 8 * self.songs]).view("<u8")

    def name(self, song):
        return bytes(self.data[self.texts + self.names[song]:self.texts + self.names[song + 1]]).decode().split("\t")

    def values(self, song, at):
        """The items at the places `at`, 32 bits each, and which of the places are in the song."""
        start, length = int(self.starts[song]), int(self.starts[song + 1] - self.starts[song])
        there = (at >= 0) & (at < length)
        rows = self.codes[4 * start:4 * (start + length)].reshape(4, length)[:, at[there]].astype(np.uint32)
        out = np.zeros(len(at), np.uint32)
        out[there] = rows[0] | rows[1] << 8 | rows[2] << 16 | rows[3] << 24
        return out, there

    def scan(self, which, tables, every):
        phases, items, _ = tables.shape
        tables = np.ascontiguousarray(tables)
        out = np.zeros((CLOSELY, 4), np.int32)
        room = np.zeros(_scan.padding() + 64, np.uint8)
        which = None if which is None else np.ascontiguousarray(which, dtype=np.int32)
        n = _scan.find(_at(self.codes), ctypes.c_int64(self.items), _at(self.starts), self.songs, _at(which), self.songs if which is None else len(which),
                       _at(tables), phases, items, every, _at(out), CLOSELY, _at(room))
        return out[:n]


def shelves(packs):
    """Songs that several packs have are looked at in the first of them only."""
    seen, out = np.zeros(0, np.uint64), []
    for p in packs:
        new = ~np.isin(p.keys, seen)
        out.append((p, None if new.all() else np.flatnonzero(new)))
        seen = np.concatenate([seen, p.keys])
    return out


def closest(shelves, odds):
    """The songs that fit best, best first: score in quarters, pack, song, place, phase. `odds` is [moments, 16, 4]."""
    items = len(odds) // PHASES
    w = np.maximum(odds[:items * PHASES], -6).reshape(items, PHASES, 8, 2, 4).transpose(1, 0, 2, 3, 4)
    tables = np.clip(np.floor((w[:, :, :, 0, None, :] + w[:, :, :, 1, :, None]) * 4 + .5), -128, 127).astype(np.int8).reshape(PHASES, items, 128)
    rough = tables[::2, ::2][:, :items // 2]
    found = [(int(f[1]), n, int(f[0])) for n, (p, which) in enumerate(shelves) for f in p.scan(which, rough, 2)]
    found = sorted(found, key=lambda f: -f[0])[:CLOSELY]
    out = []
    for n, (p, _) in enumerate(shelves):
        which = sorted(f[2] for f in found if f[1] == n)
        if which:
            out += [(int(f[1]), n, int(f[0]), int(f[2]), int(f[3])) for f in p.scan(np.array(which), tables, 1)]
    return sorted(out, key=lambda f: (-f[0], f[1], f[2]))


def _hash(text):
    h = 0xcbf29ce484222325
    for b in text.encode():
        h = ((h ^ b) * 0x100000001b3) & 0xffffffffffffffff
    return h


def write(path, songs):
    """A pack with [(title, artist, seconds, items)], byte for byte as PackWriter.kt writes it."""
    plain = lambda s: "".join(c for c in s.lower() if c.isalnum())
    starts = np.concatenate([[0], np.cumsum([len(s[3]) for s in songs])]).astype("<i4")
    codes = b"".join(np.ascontiguousarray(s[3], dtype="<u4").view(np.uint8).reshape(-1, 4).T.tobytes() for s in songs)
    texts = [f"{title}\t{artist}\t{seconds}".encode() for title, artist, seconds, _ in songs]
    names = np.concatenate([[0], np.cumsum([len(t) for t in texts])]).astype("<i4")
    at = [64, 64 + 4 * (len(songs) + 1)]
    at.append(at[1] + len(codes))
    end = at[2] + 4 * (len(songs) + 1) + int(names[-1])
    gap = -end % 8
    at.append(end + gap)
    head = struct.pack("<16i", MAGIC, VERSION, len(songs), int(starts[-1]), *at, at[3] + 8 * len(songs), *[0] * 7)
    keys = np.array([_hash(plain(title) + "|" + plain(artist)) for title, artist, _, _ in songs], dtype="<u8")
    with open(path, "wb") as f:
        f.write(head + starts.tobytes() + codes + names.tobytes() + b"".join(texts) + b"\0" * gap + keys.tobytes())
