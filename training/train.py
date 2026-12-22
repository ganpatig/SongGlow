"""
Trains the listening network. Can be stopped at any time and goes on where it was.

    python train.py <folder from data.py> <minutes> <network.pt>

The app's was trained for an hour on an integrated Intel graphics chip.
"""
import math
import os
import random
import sys
import threading
import time

import numpy as np
import torch
import torch.nn as nn
import torch.nn.functional as F

from generate import Rooms
from network import BANDS, SPAN, Net

SIZES = [(44, 24), (68, 18), (100, 12), (150, 9), (188, 7)]  # frames and recordings per piece: 3 to 12 seconds
FASTEST = 2e-3
KEPT_FOR_EXAM = 3000


def plain(values):
    """AcoustID's values as 16 numbers. They come in Gray code."""
    g = np.stack([(values >> (30 - 2 * k)) & 3 for k in range(16)], 1)
    return (g ^ (g >> 1)).astype(np.uint8)


def main():
    folder, minutes, out = sys.argv[1], float(sys.argv[2]), sys.argv[3]
    dev = "xpu" if torch.xpu.is_available() else "cuda" if torch.cuda.is_available() else "cpu"
    raw, songs, i = np.fromfile(folder + "/strangers.bin", "<u4"), [], 0
    while i < len(raw):
        n = int(raw[i])
        songs.append(raw[i + 1:i + 1 + n])
        i += n + 1
    strangers = torch.from_numpy(np.concatenate([plain(s) for s in songs[KEPT_FOR_EXAM:]])).to(dev)

    net = Net().to(dev)
    common = torch.full((16, 4), .25, device=dev)            # how often each value occurs
    scale = nn.Parameter(torch.tensor(-2.2, device=dev))
    opt = torch.optim.AdamW(list(net.parameters()) + [scale], lr=FASTEST, weight_decay=1e-3)
    spent, step, slow = 0., 0, None
    if os.path.exists(out + ".state"):
        c = torch.load(out + ".state", map_location=dev)
        net.load_state_dict(c["net"])
        opt.load_state_dict(c["opt"])
        scale.data, common, spent, step, slow = c["scale"], c["common"], c["spent"], c["step"], c["slow"]
    if slow is None:
        slow = {k: v.clone() for k, v in net.state_dict().items()}  # an average over the last steps, which does better

    def save():
        torch.save({"net": slow, "prior": common}, out)
        torch.save({"net": net.state_dict(), "opt": opt.state_dict(), "scale": scale.data, "common": common, "spent": spent, "step": step, "slow": slow}, out + ".new")
        os.replace(out + ".new", out + ".state")

    # The processor makes new recordings all the time. The graphics chip is faster, so each is used a few times.
    pool, lock, dice = {t: [] for t, _ in SIZES}, threading.Lock(), random.Random(step)
    torch.manual_seed(step + 7)
    source = iter(torch.utils.data.DataLoader(Rooms(folder, step + 11, SIZES), batch_size=None, num_workers=4, prefetch_factor=4, persistent_workers=True))

    def fill():
        while True:
            seen, want = next(source)
            with lock:
                shelf = pool[seen.shape[2] - SPAN]
                shelf.append((seen, want))
                if len(shelf) > 120:
                    shelf.pop(0)

    threading.Thread(target=fill, daemon=True).start()
    while min(map(len, pool.values())) < 8:
        time.sleep(.2)

    last = saved = time.time()
    edge, bands = SPAN // 2, torch.arange(BANDS, device=dev) / BANDS
    while spent < minutes * 60:
        now = time.time()
        spent += min(now - last, 5)
        last = now
        done = min(spent / (minutes * 60), 1)
        if now - saved > 120:
            save()
            saved = now
        opt.param_groups[0]["lr"] = FASTEST * min(1, (step + 1) / 300) * (.5 * (1 + math.cos(math.pi * done)) * .985 + .015)
        with lock:
            frames = dice.choice(SIZES)[0]
            got = [dice.choice(pool[frames]) for _ in range(4)]
        x = torch.cat([g[0] for g in got]).to(dev).float()
        want = torch.cat([g[1] for g in got]).to(dev).long()
        count = len(x)
        # Another colour each time, and room behind shorter recordings, as in the app.
        waves = torch.cos(torch.arange(1, 4, device=dev)[None, :, None] * bands * 3 + 6.28 * torch.rand(count, 3, 1, device=dev))
        x[:, 0] += ((torch.rand(count, 3, 1, device=dev) - .5) * .5 * waves).sum(1)[:, None]
        x = F.pad(x, (0, 0, 0, dice.choice((0, 48)), 0, 1))
        x[:, 2, edge:edge + frames] = 1
        said = F.log_softmax(net(x)[:, :frames + SPAN], 3)
        loss = right = F.nll_loss(said.reshape(-1, 4), want.reshape(-1))
        with torch.no_grad():
            common.mul_(.98).add_(F.one_hot(want, 4).float().mean((0, 1)) * .02)
        if done > .15:
            # What counts in the end: does the song's own place fit better than 6,000 places in other recordings?
            phase = dice.randrange(8)
            w = (said - common.log())[:, phase::8].reshape(count, -1)
            own = want[:, phase::8]
            items = own.shape[1]
            at = torch.randint(0, len(strangers) - 4 * items, (6000,), device=dev)
            other = strangers[at[:, None] + 4 * torch.arange(items, device=dev)].long()
            fit = (w @ F.one_hot(torch.cat([own, other]), 4).float().view(count + 6000, -1).T) * scale.exp()
            fit = torch.cat([fit[:, :count], fit[:, count:] + 6], 1)  # as if there were e^6 times as many
            loss = right + .15 * F.cross_entropy(fit, torch.arange(count, device=dev))
        opt.zero_grad()
        loss.backward()
        torch.nn.utils.clip_grad_norm_(net.parameters(), 2.)
        opt.step()
        step += 1
        if step % 4 == 0:
            with torch.no_grad():
                for name, v in net.state_dict().items():
                    if v.is_floating_point():
                        slow[name].lerp_(v, max(.008, 40 / (step + 40)))
                    else:
                        slow[name].copy_(v)
        if step % 400 == 0:
            print("%5.1f minutes, step %d: loss %.4f" % (spent / 60, step, right.item()), flush=True)
    save()


if __name__ == "__main__":
    main()
