"""
What the listening network sees, what it has to say, and the network itself.

AcoustID describes a recording by one 32-bit value every 1365 samples at 11,025 Hz, about an eighth of a second. Each
value holds 16 numbers from 0 to 3 that compare the notes around that moment with each other. That works well for files
and badly for a phone in a noisy room. So instead of computing the values from what the phone hears, a network guesses
them, and says how sure it is of each.
"""
import math

import torch
import torch.nn as nn
import torch.nn.functional as F

CLEAN_RATE = 11025            # what AcoustID works with
HALF = 1365 / 2               # the network looks at every half of the time between two values
RATE = 16000                  # what the phone records
HOP = HALF / CLEAN_RATE * RATE
WINDOW = 5944
FFT = 8192
BANDS = 168                   # 24 per octave, seven octaves
LOWEST = 43.0
SPAN = 38                     # a value is made from 39 frames, so the first one starts 19 half steps before its middle

# Chromaprint's 16 filters: kind, first note, notes, width, and the three limits between the numbers 0 to 3.
FILTERS = [
    (0, 4, 3, 15, 1.98215, 2.35817, 2.63523), (4, 4, 6, 15, -1.03809, -0.651211, -0.282167),
    (1, 0, 4, 16, -0.298702, 0.119262, 0.558497), (3, 8, 2, 12, -0.105439, 0.0153946, 0.135898),
    (3, 4, 4, 8, -0.142891, 0.0258736, 0.200632), (4, 0, 3, 5, -0.826319, -0.590612, -0.368214),
    (1, 2, 2, 9, -0.557409, -0.233035, 0.0534525), (2, 7, 3, 4, -0.0646826, 0.00620476, 0.0784847),
    (2, 6, 2, 16, -0.192387, -0.029699, 0.215855), (2, 1, 3, 2, -0.0397818, -0.00568076, 0.0292026),
    (5, 10, 1, 15, -0.53823, -0.369934, -0.190235), (3, 6, 2, 10, -0.124877, 0.0296483, 0.139239),
    (2, 1, 1, 14, -0.101475, 0.0225617, 0.231971), (3, 5, 6, 4, -0.0799915, -0.00729616, 0.063262),
    (1, 9, 2, 12, -0.272556, 0.019424, 0.302559), (3, 4, 2, 14, -0.164292, -0.0321188, 0.0846339),
]


def _notes():
    """Which of the 12 notes each line of a 4096-point spectrum belongs to, as Chromaprint sees it."""
    first, last = round(28 * 4096 / CLEAN_RATE), round(3520 * 4096 / CLEAN_RATE)
    m = torch.zeros(12, 2049)
    for i in range(first, last):
        octave = math.log2(i * CLEAN_RATE / 4096 / 27.5)
        m[int(12 * (octave - math.floor(octave))), i] = 1
    return m


class Codes(nn.Module):
    """The right answers: the 16 numbers for clean sound at 11,025 Hz, at every half step."""

    def __init__(self):
        super().__init__()
        self.register_buffer("notes", _notes())
        self.register_buffer("window", torch.hamming_window(4096, periodic=False))
        self.register_buffer("smooth", torch.tensor([.25, .75, 1., .75, .25]))
        self.register_buffer("limits", torch.tensor([f[4:] for f in FILTERS]))

    def forward(self, x, frames):
        starts = torch.round(torch.arange(frames + 2 * 19, device=x.device) * HALF).long()
        at = starts[:, None] + torch.arange(4096, device=x.device)
        power = torch.fft.rfft(x[:, at] * self.window).abs() ** 2
        e = power @ self.notes.T
        # The filters reach over whole steps, which are every other frame here.
        e = sum(e[:, 2 * i:e.shape[1] - 8 + 2 * i] * self.smooth[i] for i in range(5))
        e = e / e.norm(dim=2, keepdim=True).clamp_min(1e-9)
        sums = F.pad(e, (1, 0)).cumsum(2)

        def area(x1, y1, x2, y2):
            band = sums[:, :, y2] - sums[:, :, y1]
            return band.unfold(1, 2 * 16 - 1, 1)[:, :, ::2][:, :, x1:x2].sum(2)

        out = []
        for kind, y, h, w, *_ in FILTERS:
            if kind == 0:
                plus, minus = area(0, y, w, y + h), 0
            elif kind == 1:
                plus, minus = area(0, y + h // 2, w, y + h), area(0, y, w, y + h // 2)
            elif kind == 2:
                plus, minus = area(w // 2, y, w, y + h), area(0, y, w // 2, y + h)
            elif kind == 3:
                plus = area(0, y + h // 2, w // 2, y + h) + area(w // 2, y, w, y + h // 2)
                minus = area(0, y, w // 2, y + h // 2) + area(w // 2, y + h // 2, w, y + h)
            elif kind == 4:
                third = h // 3
                plus, minus = area(0, y + third, w, y + 2 * third), area(0, y, w, y + third) + area(0, y + 2 * third, w, y + h)
            else:
                third = w // 3
                plus, minus = area(third, y, 2 * third, y + h), area(0, y, third, y + h) + area(2 * third, y, w, y + h)
            out.append(torch.log((1 + plus) / (1 + minus)))
        return (torch.stack(out, 2)[..., None] >= self.limits).sum(3)


class Look(nn.Module):
    """What the network sees: loudness in 168 narrow bands, every 62 ms. The app has the same in SoundLook.kt."""

    def __init__(self):
        super().__init__()
        f = torch.arange(FFT // 2 + 1) * RATE / FFT
        pitch = LOWEST * 2 ** (torch.arange(-1, BANDS + 1) / 24.)
        bands = torch.zeros(BANDS, len(f))
        for i in range(BANDS):
            low, mid, high = pitch[i], pitch[i + 1], pitch[i + 2]
            shape = torch.minimum((f - low) / (mid - low), (high - f) / (high - mid)).clamp_min(0)
            if shape.sum() < 1:  # finer than the spectrum: take the two lines next to it
                k = float(mid) * FFT / RATE
                j = int(k)
                shape = torch.zeros(len(f))
                shape[j], shape[j + 1] = 1 - (k - j), k - j
            bands[i] = shape / shape.sum()
        self.register_buffer("bands", bands)
        self.register_buffer("window", torch.hann_window(WINDOW, periodic=False))

    def forward(self, x, frames):
        at = torch.round(torch.arange(frames, device=x.device) * HOP).long()[:, None] + torch.arange(WINDOW, device=x.device)
        power = torch.fft.rfft(x[:, at] * self.window, n=FFT).abs() ** 2
        e = torch.log(power @ self.bands.T + 1e-9)
        whole = e - e.mean((1, 2), keepdim=True)      # against the whole recording
        own = e - e.mean(1, keepdim=True)             # against each band's own average
        parts = [whole / whole.std((1, 2), keepdim=True).clamp_min(1e-3), own / own.std((1, 2), keepdim=True).clamp_min(1e-3), torch.ones_like(e)]
        return F.pad(torch.stack(parts, 1), (0, 0, SPAN // 2, SPAN // 2))


def _block(i, o, k, **more):
    return nn.Sequential(nn.Conv2d(i, o, k, bias=False, **more), nn.BatchNorm2d(o), nn.ReLU(True))


class Net(nn.Module):
    """
    Takes two frames at a time, because neighbours share five sixths of their sound, and gives the numbers of both.

    First it finds tones and their overtones in the picture. Then it folds the seven octaves onto each other, since
    Chromaprint cares about notes and not about octaves, and in the end it looks along the time.
    """

    def __init__(self, c=(20, 32, 44), wide=288, narrow=144):
        super().__init__()
        self.a = nn.Sequential(_block(5, c[0], (3, 7), padding=(1, 3), stride=(1, 2)), _block(c[0], c[1], 3, padding=1), _block(c[1], c[2], 3, padding=1))
        self.o = _block(c[2] * 7, 64, 1)
        self.p = _block(64, 56, 3, padding=1)
        self.t1 = nn.Conv1d(56 * 12, wide, 1)
        self.t = nn.ModuleList([nn.Sequential(
            nn.BatchNorm1d(wide), nn.ReLU(True), nn.Conv1d(wide, narrow, 1, bias=False),
            nn.BatchNorm1d(narrow), nn.ReLU(True), nn.Conv1d(narrow, narrow, 5, padding=2 * d, dilation=d, bias=False),
            nn.BatchNorm1d(narrow), nn.ReLU(True), nn.Conv1d(narrow, wide, 1),
        ) for d in (1, 1, 2, 2, 3, 1)])
        self.out = nn.Sequential(nn.BatchNorm1d(wide), nn.ReLU(True), nn.Conv1d(wide, 128, 1))

    @staticmethod
    def paired(x):
        """[batch, 3, frames, bands] with an even number of frames to [batch, 5, pairs, bands]"""
        b, _, t, w = x.shape
        x = x.view(b, 3, t // 2, 2, w)
        return torch.cat([x[:, 0].transpose(1, 2), x[:, 1].transpose(1, 2), x[:, 2:, :, 0]], 1)

    def pairs(self, x):
        """[batch, 5, pairs, bands] to [batch, 128, pairs]: for either frame, 16 numbers and 4 values the unscaled log odds."""
        b, _, t, _ = x.shape
        y = self.a(x)
        c = y.shape[1]
        y = y.view(b, c, t, 7, 12).permute(0, 1, 3, 2, 4).reshape(b, c * 7, t, 12)
        y = self.p(self.o(y))
        y = self.t1(y.permute(0, 1, 3, 2).reshape(b, -1, t))
        for block in self.t:
            y = y + block(y)
        return self.out(y)

    def forward(self, x):
        """[batch, 3, frames, bands] to [batch, frames, 16, 4]"""
        y = self.pairs(self.paired(x))
        b, _, t = y.shape
        return y.view(b, 2, 16, 4, t).permute(0, 4, 1, 2, 3).reshape(b, 2 * t, 16, 4)
