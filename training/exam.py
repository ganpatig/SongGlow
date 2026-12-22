"""
How often would the app name the song? Noisy clips of songs the network has never heard, against real AcoustID recordings.

    python exam.py <network.pt> <exam folder> <strangers.bin> [every nth value is stored, default 4]
"""
import sys
import time

import numpy as np
import torch
import torch.nn.functional as F

from network import HOP, WINDOW, Look, Net

LIBRARY = 70000
APART = 60


def bank(songs, every):
    """All songs in one row, with gaps in which nothing fits."""
    rows, own = [], []
    for s, c in enumerate(songs):
        c = c[::every]
        rows += [np.full((APART, 16), 4), c]
        own += [np.full(APART + len(c), s)]
    rows.append(np.full((APART, 16), 4))
    own.append(np.full(APART, len(songs) - 1))
    return np.concatenate(rows), np.concatenate(own)


def main():
    path, folder, strange = sys.argv[1:4]
    every = int(sys.argv[4]) if len(sys.argv) > 4 else 4
    dev = "xpu" if torch.xpu.is_available() else "cuda" if torch.cuda.is_available() else "cpu"
    saved = torch.load(path, map_location=dev)
    net = Net().to(dev)
    net.load_state_dict(saved["net"])
    net.eval()
    look, common = Look().to(dev), saved["prior"].log()

    raw, songs, i = np.fromfile(strange, "<u4"), [], 0
    while i < len(raw) and len(songs) < 3000:  # training never saw the first 3,000
        n = int(raw[i])
        g = np.stack([(raw[i + 1:i + 1 + n] >> (30 - 2 * k)) & 3 for k in range(16)], 1)
        songs.append((g ^ (g >> 1)).astype(np.int64))  # AcoustID counts 0, 1, 3, 2
        i += n + 1
    rows = [list(map(int, line.split())) for line in open(folder + "/clips.txt")]
    count = max(r[0] for r in rows) + 1
    mine = [np.stack([(c >> (2 * k)) & 3 for k in range(16)], 1).astype(np.int64) for c in (np.fromfile(f"{folder}/{n}.codes", "<u4") for n in range(count))]

    def ready(songs):
        r, own = bank(songs, every)
        return F.one_hot(torch.from_numpy(r), 5)[:, :, :4].reshape(len(r), 64).T[None].to(dev).half(), torch.from_numpy(own).to(dev), len(songs)

    known, others = ready(mine), ready(songs)

    def best(weights, where):
        songs, own, n = where
        fit = F.conv1d(songs, weights.permute(0, 2, 1).half())[0].float()
        return torch.full((len(fit), n), -1e4, device=dev).scatter_reduce_(1, own[None, :fit.shape[1]].expand(len(fit), -1), fit, "amax")

    kinds, total, start, phases = {}, [], time.time(), 2 * every
    for r in rows:
        kinds.setdefault((r[6], r[4], -r[5], r[1]), []).append(r)
    with torch.no_grad():
        for (talk, seconds, snr, h), clips in sorted(kinds.items()):
            x = np.stack([np.fromfile(f"{folder}/{r[0]}-{r[1]}-{r[2]}.s16", "<i2") for r in clips]).astype(np.float32)
            frames = int((x.shape[1] - WINDOW) // HOP) & ~1
            heard = torch.log_softmax(torch.cat([net(look(torch.from_numpy(p).to(dev), frames)) for p in np.array_split(x, 4)]).float(), 3) - common
            m = o = None
            for p in range(phases):
                w = heard[:, p::phases]
                w = w.reshape(len(w), w.shape[1], 64)
                b = torch.cat([best(q, known) for q in w.split(40)])
                m = b if m is None else torch.maximum(m, b)
                if p % every == 0:
                    b = torch.cat([best(q, others) for q in w.split(40)])
                    o = b if o is None else torch.maximum(o, b)
            n = np.array([r[0] for r in clips])
            m, o = m.cpu().numpy(), np.sort(o.cpu().numpy(), 1)
            me, top = m[np.arange(len(n)), n], o[:, -1]
            # How much the best stranger gains when there are ten times as many of them.
            tenfold = (o[:, -3:].mean(1) - o[:, [-11, -21, -31]].mean(1)).mean()
            far = np.log10(LIBRARY / len(songs)) * tenfold
            first, clear = 100 * (me > top + far).mean(), 100 * (me > top + far + tenfold).mean()
            total.append(clear)
            print("%2d s %+3d dB%s  first among 70,000: %3.0f%%   clearly: %3.0f%%   (song %.0f, best stranger %.0f, tenfold +%.1f)" % (seconds, -snr, " talk" if talk else "     ", first, clear, me.mean(), top.mean(), tenfold), flush=True)
    print("clearly, on average: %.1f%%   %d s" % (np.mean(total), time.time() - start))


if __name__ == "__main__":
    main()
