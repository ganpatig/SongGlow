"""
The referee: looks at how the closest songs fit, item by item, and says how sure it is of each. The app has it in Referee.kt.

    python referee.py examples <data folder> <exam folder> <network.pt> <first song> <last song> <how many each> <examples folder> <song pack>...
    python referee.py train <voices> <seconds> <referee.pt> <examples folder>...
    python referee.py test <referee.pt> <examples of known songs> <examples of unknown songs>...
    python referee.py export <referee.pt> <referee.bin> <expected.txt>

It is trained with songs that the listening network has never heard and that are in no pack. Their fingerprints form a small
pack of their own, so every recording counts twice: as a song the phone knows, and as one it does not know.

The app's has four voices and was trained for 100 seconds. Eight were hardly better, and larger ones were worse.
"""
import os
import sys
import time
from concurrent.futures import ProcessPoolExecutor, ThreadPoolExecutor

import numpy as np
import torch
import torch.nn as nn
import torch.nn.functional as F

dev = "xpu" if torch.xpu.is_available() else "cuda" if torch.cuda.is_available() else "cpu"
RATE = 16000
LENGTHS = (3.5, 4.5, 6.5, 9, 12)   # seconds heard when the app looks in its packs
MOST = 48                          # closest songs that are looked at
ALIKE = 4                          # other places in the same song, as lookalikes
INPUTS, MORE = 4, 6
NEVER = -30.


class Voice(nn.Module):
    """For every candidate the logarithm of how much more likely it is than that none of them is playing."""

    def __init__(self, hidden=12, kept=8, last=8):
        super().__init__()
        self.one = nn.Conv1d(16 * INPUTS, hidden, 3, padding=1)
        self.two = nn.Conv1d(hidden, kept, 1)
        self.three = nn.Linear(kept + MORE, last)
        self.last = nn.Linear(last, 1)

    def forward(self, x, there, more):
        """x [songs, 16 values x INPUTS, items], there [songs, items]: 1 where the song has an item, more [songs, MORE]"""
        y = F.relu(self.one(x * there[:, None]))
        y = (F.relu(self.two(y)) * there[:, None]).sum(2) / 8
        return self.last(F.relu(self.three(torch.cat([y, more], 1))))[:, 0]


# ---- Examples ----

def across_a_room(job):
    """The exam's kind of room."""
    from exam_clips import hear
    data, voices, n, j, seed = job
    music = np.load(data + "/more16.npy", mmap_mode="r")[n].astype(np.float64)
    talkers = np.load(voices, mmap_mode="r")
    dice = np.random.default_rng([seed, n, j])
    length = 12 * RATE
    at = int(dice.integers(8000, len(music) - length - 8000))
    snr, voice = float(dice.uniform(-8, 12)), None
    if dice.random() < .35:
        talk = talkers[int(dice.integers(len(talkers)))].astype(np.float64)
        skip = int(dice.integers(len(talk) - length))
        voice = talk[skip:skip + length]
    return hear(music[at:at + length], snr, int(dice.integers(1 << 30)), voice), n


def in_training_rooms(data, music, songs, seed):
    """The training's kind of room: echoes measured in real ones, all kinds of noise, several people talking."""
    from generate import Rooms, rms
    rooms, length, k = Rooms(data, seed, []), 12 * RATE, 18
    load = lambda name: np.load(f"{data}/{name}.npy", mmap_mode="r")
    rooms.noise, rooms.speech, rooms.echoes = load("noise"), load("speech"), torch.from_numpy(np.array(load("rir")))
    rooms.hz = {k: torch.linspace(0, 8000, (1 << (k - 1)) + 1).clamp_min(1)}
    dice = np.random.default_rng(seed)
    torch.manual_seed(seed)
    out = []
    for i in range(0, len(songs), 64):
        some = songs[i:i + 64]
        count = len(some)
        below = lambda m: torch.randint(m, (count,))
        cut = lambda bank: rooms.cut(bank, below(len(bank)), below(bank.shape[1] - length), length)
        ats = dice.integers(8000, music.shape[1] - length - 8000, count)
        sound = torch.from_numpy(np.stack([music[n, a:a + length] for n, a in zip(some, ats)]).astype(np.float32))
        y = rooms.room(sound / rms(sound), k, count, .15)
        hiss = torch.fft.irfft(torch.randn(count, (1 << (k - 1)) + 1, dtype=torch.complex64) / rooms.hz[k] ** (torch.rand(count, 1) * 1.1), n=1 << k)[:, :length]
        hiss, noise, talk = hiss / rms(hiss), cut(rooms.noise), 0
        noise = noise / rms(noise)
        for j in range(3):
            voice = cut(rooms.speech)
            talk = talk + voice / rms(voice) * (1. if j == 0 else (torch.rand(count, 1) < .35).float() * torch.rand(count, 1))
        talk = rooms.room(talk, k, count, 0, .5)
        talk = talk / rms(talk)
        kind = torch.rand(count, 1)
        z = torch.where(kind < .33, hiss, torch.where(kind < .55, noise + .1 * hiss, torch.where(kind < .85, talk + .05 * hiss, talk + noise * torch.rand(count, 1) + .1 * hiss)))
        y = y / rms(y) + z / rms(z) * 10 ** (-(-9 + 24 * torch.rand(count, 1)) / 20)
        y = (y / rms(y) * 1500).clamp(-32768, 32767).numpy().astype(np.int16)
        out += [(y[i], n) for i, n in enumerate(some)]
    return out


def examples(data, exam, network, first, last, each, out, *packs):
    from network import HOP, WINDOW, Codes, Look, Net
    from packs import Pack, closest, shelves, write
    os.makedirs(out, exist_ok=True)
    music, clean = np.load(data + "/more16.npy", mmap_mode="r"), np.load(data + "/more11.npy", mmap_mode="r")
    songs = list(range(first, min(last, len(music))))
    with ProcessPoolExecutor(6) as pool:
        heard = list(pool.map(across_a_room, [(data, exam + "/voices.npy", n, j, first) for n in songs for j in range(0, each, 2)], chunksize=40))
    heard += in_training_rooms(data, music, [n for n in songs for _ in range(1, each, 2)], first + 1)

    saved = torch.load(network, map_location=dev)
    net, look, codes = Net().to(dev), Look().to(dev), Codes().to(dev)
    net.load_state_dict(saved["net"])
    net.eval()
    own, common = [], saved["prior"].log()
    with torch.no_grad():
        for n in songs:
            v = codes(torch.from_numpy(clean[n].astype(np.float32))[None].to(dev), 436)[0, ::8].cpu().numpy().astype(np.uint32)
            own.append((f"Free {n}", f"Artist {n}", 30, (v << (2 * np.arange(16, dtype=np.uint32))).sum(1).astype("<u4")))
        write(out + "/own.pack", own)
        where = shelves([Pack(p) for p in packs] + [Pack(out + "/own.pack")])
        row = {n: i for i, n in enumerate(songs)}
        for seconds in LENGTHS:
            odds, samples = [], int(seconds * RATE)
            frames = (samples - WINDOW) // HOP // 2 * 2
            for i in range(0, len(heard), 40):
                x = torch.from_numpy(np.stack([h[0][:samples] for h in heard[i:i + 40]]).astype(np.float32)).to(dev)
                odds.append((torch.log_softmax(net(look(x, int(frames))).float(), 3) - common).cpu().numpy().astype(np.float16))
            odds = np.concatenate(odds)

            def one(i):
                best = closest(where, odds[i].astype(np.float32))
                items = odds.shape[1] // 8
                places, values, there, mine = np.zeros((MOST, 5), np.int32), np.zeros((MOST, items), np.uint32), np.zeros((MOST, items), bool), -1
                places[:, 0] = -9999
                for k, b in enumerate(best[:MOST]):
                    places[k] = b
                    values[k], there[k] = where[b[1]][0].values(b[2], b[3] + np.arange(items))
                    if b[1] == len(where) - 1 and b[2] == row[heard[i][1]]:
                        mine = k
                field = [best[min(k, len(best) - 1)][0] for k in (9, 99)]
                return places, values, there, mine, field

            with ThreadPoolExecutor(8) as pool:
                found = list(pool.map(one, range(len(heard))))
            places, values, there, mine, field = (np.array([f[i] for f in found]) for i in range(5))
            np.savez(f"{out}/{seconds}.npz", odds=odds, places=places, values=values, there=there, mine=mine, field=field, song=[row[h[1]] for h in heard], own=len(where) - 1)
            print(f"{seconds} s: the right song is first in {100 * (mine == 0).mean():.0f} %, among the closest {MOST} in {100 * (mine >= 0).mean():.0f} %", flush=True)


# ---- What the referee sees ----

class Examples:
    """All examples of one length."""

    def __init__(self, folder, seconds, lookalikes):
        z = np.load(f"{folder}/{seconds}.npz")
        put = lambda name, kind: torch.from_numpy(z[name].astype(kind)).to(dev)
        self.odds, self.places, self.values, self.there = put("odds", np.float16), put("places", np.int64), put("values", np.int64), put("there", bool)
        self.mine, self.field, self.song = put("mine", np.int64), put("field", np.float32) / 4, put("song", np.int64)
        self.own = int(z["own"])  # which of the packs has the songs that were played
        self.count, self.items, self.lookalikes = len(self.mine), self.values.shape[2], ALIKE if lookalikes else 0
        if lookalikes:
            self.add_lookalikes(folder)

    @torch.no_grad()
    def add_lookalikes(self, folder):
        """The best other places in the song itself: alike, but not what is playing."""
        from packs import Pack
        pack = Pack(folder + "/own.pack")
        length, items = int(pack.starts[1]), self.items
        rows = torch.from_numpy(pack.codes.reshape(-1, 4, length).astype(np.int64)).to(dev)
        own = (rows[:, 0] | rows[:, 1] << 8 | rows[:, 2] << 16 | rows[:, 3] << 24)[self.song]
        at = torch.arange(-items // 2, length - items // 2, device=dev)
        k = at[:, None] + torch.arange(items, device=dev)
        inside = (k >= 0) & (k < length)
        new = [[], [], []]
        for i in torch.arange(self.count, device=dev).split(64):
            values = own[i][:, k.clamp(0, length - 1)] * inside
            fit = torch.stack([(self.given(self.by_phase(i)[:, p, None], numbers(values)).sum(3) * inside).sum(2) for p in range(8)], 2)
            place = self.places[i, self.mine[i].clamp_min(0)]
            away = ((at[None, :, None] * 8 - torch.arange(8, device=dev)) - (place[:, 3] * 8 - place[:, 4])[:, None, None]).abs()
            here = place[:, 3, None] + torch.arange(items, device=dev)
            playing = numbers(own[i].gather(1, here.clamp(0, length - 1)))
            same = ((numbers(values) == playing[:, None]) * inside[None, :, :, None]).float().sum((2, 3)) / (16 * inside.sum(1).clamp_min(1))
            # Where it repeats itself exactly, that is just as right.
            fit = fit.masked_fill(away < 16, -1e4).masked_fill((same > .85)[:, :, None], -1e4)
            fit, phase = fit.max(2)
            top, j = fit.topk(ALIKE, 1)
            good = (top > -1e3) & (self.mine[i] >= 0)[:, None]
            new[0].append(torch.stack([torch.where(good, (top * 4).round().long(), -9999), torch.zeros_like(j), torch.zeros_like(j), at[j], phase.gather(1, j)], 2))
            new[1].append(values.gather(1, j[..., None].expand(-1, -1, items)))
            new[2].append(inside[j])
        self.places, self.values, self.there = (torch.cat([old, torch.cat(n)], 1) for old, n in zip((self.places, self.values, self.there), new))

    def by_phase(self, i):
        """[examples, 8 phases, items, 16, 4]"""
        return self.odds[i, :self.items * 8].float().clamp_min(-6).view(len(i), self.items, 8, 16, 4).permute(0, 2, 1, 3, 4)

    @staticmethod
    def given(odds, values):
        """What each number of the songs adds to their score."""
        return odds.expand(-1, values.shape[1], -1, -1, -1).gather(4, values[..., None])[..., 0]

    def inputs(self, i):
        place, there = self.places[i], self.there[i].float()
        odds = self.by_phase(i)[torch.arange(len(i), device=dev)[:, None], place[:, :, 4].clamp(0, 7)]
        values = numbers(self.values[i])
        gives = odds.gather(4, values[..., None])[..., 0]
        hoped = (torch.softmax(odds, 4) * odds).sum(4)
        changes = torch.zeros_like(gives)
        changes[:, :, 1:] = (values[:, :, 1:] != values[:, :, :-1]).float()
        x = torch.stack([gives / 2, hoped, odds.amax(4), changes], 4).permute(0, 1, 3, 4, 2)
        score, tenth, hundredth = place[:, :, 0].float() / 4, self.field[i, :1].expand(place.shape[:2]), self.field[i, 1:].expand(place.shape[:2])
        more = torch.stack([score / 50, (score - tenth) / 20, (tenth - hundredth) / 20, score / hoped.sum((2, 3)).clamp_min(4), there.sum(2) / 20, tenth / 50], 2)
        return x.reshape(-1, 16 * INPUTS, self.items), there.view(-1, self.items), more.view(-1, MORE), place[:, :, 0] > -9999

    def said(self, net, i):
        return self.all_said([net], i)[0]

    def all_said(self, nets, i):
        x, there, more, real = self.inputs(i)
        return [net(x, there, more).view(len(i), -1).masked_fill(~real, NEVER) for net in nets]


def numbers(values):
    return (values[..., None] >> (2 * torch.arange(16, device=dev))) & 3


# ---- Training ----

def loss(said, mine, lookalikes):
    """Once with the song among the candidates, and once as if no pack had it, but one had songs like it."""
    none = torch.zeros(len(said), 1, device=dev)  # stands for "none of these"
    nothing = torch.full_like(mine, said.shape[1])
    there, extra = mine >= 0, torch.zeros_like(said, dtype=torch.bool)
    extra[:, -lookalikes:] = True
    own = torch.arange(said.shape[1], device=dev)[None] == mine[:, None]
    known = F.cross_entropy(torch.cat([said.masked_fill(extra, NEVER), none], 1), torch.where(there, mine, nothing), reduction="none")
    return (known * torch.where(there, 1., .3)).mean() + F.cross_entropy(torch.cat([said.masked_fill(own, NEVER), none], 1), nothing)


def train(voices, seconds, out, *folders):
    sets = [Examples(f, s, True) for f in folders for s in LENGTHS]
    size = np.array([s.count for s in sets], float)
    torch.manual_seed(5)
    dice = np.random.default_rng(5)
    nets = [Voice().to(dev) for _ in range(voices)]
    opt = torch.optim.AdamW([p for net in nets for p in net.parameters()], 3e-3, weight_decay=.01)
    start, step = time.time(), 0
    while time.time() - start < seconds:  # longer is not better: they begin to learn the examples by heart
        opt.param_groups[0]["lr"] = 3e-3 * min(1, step / 100) * (1 - (time.time() - start) / seconds) ** 1.2 + 1e-6
        some = sets[dice.choice(len(sets), p=size / size.sum())]
        i = torch.randint(some.count, (96,), device=dev)
        errors = [loss(said, some.mine[i], some.lookalikes) for said in some.all_said(nets, i)]
        opt.zero_grad()
        sum(errors).backward()
        for net in nets:
            nn.utils.clip_grad_norm_(net.parameters(), 1.)
        opt.step()
        step += 1
        if step % 400 == 0:
            print(f"step {step}: loss {', '.join('%.2f' % e.item() for e in errors)}", flush=True)
    torch.save([{k: v.cpu() for k, v in net.state_dict().items()} for net in nets], out)


def load(path):
    nets = [Voice().to(dev) for _ in torch.load(path, map_location=dev)]
    for net, numbers_ in zip(nets, torch.load(path, map_location=dev)):
        net.load_state_dict(numbers_)
        net.eval()
    return lambda *x: torch.stack([net(*x) for net in nets]).mean(0)


# ---- Whole rounds of listening ----

def played(pack, song):
    """How much more a song is played than others, as a logarithm. The first pack is the one for the whole world."""
    return np.where(pack == 0, np.log(15200 / (song + 710)), np.log(5580 / (song + 470)))


# Pack, first and last song, and what percentage of all plays in the US they get
PLAYS = [(0, 0, 100, 2.9), (0, 100, 300, 4.3), (0, 300, 1000, 10.2), (0, 1000, 3000, 16), (0, 3000, 10000, 22.5), (0, 10000, 20000, 13.8),
         (1, 0, 300, 3.7), (1, 300, 1000, 4), (1, 1000, 3000, 5.6), (1, 3000, 10000, 7.9), (1, 10000, 30000, 6.9), (1, 30000, 50000, 2.1)]


@torch.no_grad()
def rounds(net, folder, known, weight=.7):
    """How sure the referee is of the best song after each length, and whether that is the right one."""
    dice, sure, right, rank = np.random.default_rng(1), [], [], None
    for seconds in LENGTHS:
        e = Examples(folder, seconds, False)
        said = torch.cat([e.said(net, i) for i in torch.arange(e.count, device=dev).split(200)]).cpu().numpy()
        places, mine, every = e.places.cpu().numpy(), e.mine.cpu().numpy(), np.arange(e.count)
        if rank is None:  # the free songs are as well known as what is really played
            part = dice.choice(len(PLAYS), e.count, p=np.array([p[3] for p in PLAYS]) / sum(p[3] for p in PLAYS))
            rank = np.array([played(np.array(PLAYS[p][0]), dice.integers(PLAYS[p][1], PLAYS[p][2])) for p in part])
        bonus, has = played(places[:, :, 1], places[:, :, 2]), mine >= 0
        bonus[every[has], mine[has]] = rank[has]
        said = said + weight * bonus
        if not known:  # then none of the played songs is, nor its remix from the same album
            said[places[:, :, 1] == e.own] = NEVER
        top = np.maximum(said.max(1), 0)
        e_ = np.exp(said - top[:, None])
        best = said.argmax(1)
        p = e_[every, best] / (e_.sum(1) + np.exp(-top))
        sure.append(np.log(np.maximum(p, 1e-12) / np.maximum(1 - p, 1e-9)))
        right.append(best == mine)
    return np.stack(sure, 1), np.stack(right, 1)


def test(path, known, *unknown):
    net = load(path)
    sure, right = rounds(net, known, True)
    strange = np.concatenate([rounds(net, u, False)[0] for u in unknown])
    print(f"{len(sure)} rounds with known songs, {len(strange)} with unknown ones")
    for limit in np.arange(1, 4.1, .25):
        named, first = (sure >= limit).any(1), (sure >= limit).argmax(1)
        good = named & right[np.arange(len(sure)), first]
        print(f"limit {limit:.2f}: unknown songs get a name in {100 * (strange >= limit).any(1).mean():.2f} %, known ones a wrong name in {100 * (named & ~good).mean():.2f} %, "
              f"and the right one within {', '.join(f'{s} s in {100 * (good & (first <= j)).mean():.0f} %' for j, s in enumerate(LENGTHS))}")


# ---- For the phone ----

def export(path, binary, expected):
    """The weights as they lie in the app, and what they have to say about a made-up input (RefereeTest.kt)."""
    global dev
    dev = "cpu"
    rows = []
    for s in torch.load(path, map_location=dev):
        rows += [s["one.weight"].permute(0, 2, 1), s["one.bias"], s["two.weight"], s["two.bias"], s["three.weight"], s["three.bias"], s["last.weight"], s["last.bias"]]
    np.concatenate([r.reshape(-1).numpy() for r in rows]).astype("<f4").tofile(binary)

    state = 7

    def dice():
        nonlocal state
        state = (state * 1103515245 + 12345) & 0x7fffffff
        return state >> 16

    items = 17
    odds = np.array([dice() % 1024 / 1023 * 8 - 6.5 for _ in range(items * 8 * 64)], np.float32).reshape(1, items * 8, 16, 4)
    songs = [np.array([dice() | dice() << 16 for _ in range(40)], np.int64) & 0xffffffff for _ in range(3)]
    e = Examples.__new__(Examples)
    e.items, e.odds, e.field = items, torch.from_numpy(odds), torch.full((1, 2), 90 / 4)
    e.places = torch.tensor([[(500, 0, 0, 3, 2), (330, 0, 1, -6, 7), (90, 0, 2, 30, 0)]])
    at = e.places[0, :, 3, None] + torch.arange(items)
    e.there = ((at >= 0) & (at < 40))[None]
    e.values = torch.stack([torch.from_numpy(s)[a.clamp(0, 39)] for s, a in zip(songs, at)])[None] * e.there
    said = e.said(load(path), torch.arange(1))[0].tolist()
    with open(expected, "w", newline="\n") as f:
        f.write(" ".join("%.5f" % v for v in said) + "\n")
    print(f"{os.path.getsize(binary)} bytes, expected: {said}")


if __name__ == "__main__":
    kind = {"examples": (str, str, str, int, int, int), "train": (int, float), "test": (), "export": ()}[sys.argv[1]]
    given = sys.argv[2:]
    given[:len(kind)] = [k(g) for k, g in zip(kind, given)]
    globals()[sys.argv[1]](*given)
