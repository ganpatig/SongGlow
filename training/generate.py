"""Makes noisy recordings of music for training: through a small speaker, across a room, with noise or people talking."""
import numpy as np
import torch
import torch.nn.functional as F

from network import CLEAN_RATE, HALF, HOP, SPAN, WINDOW, Codes, Look

LEFT_OUT = 60       # songs only the exam uses
MARGIN = 60 * 640


def rms(a):
    return a.pow(2).mean(1, keepdim=True).sqrt().clamp_min(1e-6)


class Rooms(torch.utils.data.IterableDataset):
    """Endless batches of what the network sees, and the values it should say."""

    def __init__(self, folder, seed, sizes):
        self.folder, self.seed, self.sizes = folder, seed, sizes

    def __iter__(self):
        worker = torch.utils.data.get_worker_info()
        torch.set_num_threads(1)
        torch.manual_seed(self.seed * 1000 + (worker.id if worker else 0))
        load = lambda name: np.load(f"{self.folder}/{name}.npy", mmap_mode="r")
        self.m16, self.m11, self.noise, self.speech = map(load, ("m16", "m11", "noise", "speech"))
        self.echoes = torch.from_numpy(np.load(self.folder + "/rir.npy"))
        self.codes, self.look = Codes(), Look()
        self.hz = {k: torch.linspace(0, 8000, (1 << (k - 1)) + 1).clamp_min(1) for k in (17, 18)}
        while True:
            for j in torch.randperm(len(self.sizes)):
                yield self.batch(*self.sizes[j])

    @staticmethod
    def cut(bank, rows, at, n):
        return torch.from_numpy(np.stack([bank[int(r), int(a):int(a) + n] for r, a in zip(rows, at)]).astype(np.float32))

    def colour(self, k, count, strength=1.):
        """How a loudspeaker, a room and a microphone change what is loud: little bass, less treble, and slow waves between."""
        z = torch.cat([torch.ones(1), 2 ** torch.linspace(0, 12.9658, 400)[1:]])
        pitch = torch.log2(z)[None]
        any_of = lambda a, b: a + (b - a) * torch.rand(count, 1)
        g = -10 * torch.log10(1 + (2 ** any_of(5., 8.5) / z) ** (2 * any_of(.5, 3.))) - 10 * torch.log10(1 + (z / 2 ** any_of(11.5, 13.2)) ** (2 * any_of(.5, 3.)))
        for j in (1., 2., 3.):
            g = g + strength * any_of(-4, 4) * torch.cos(pitch * j * 1.2 + any_of(0, 6.28))
        g = 10 ** (g / 20)
        at = (torch.log2(self.hz[k]) * 399 / 12.9658).clamp(0, 398.99)
        i = at.long()
        return g[:, i] * (1 - (at - i)) + g[:, i + 1] * (at - i)

    def room(self, sound, k, count, dry, strength=1.):
        echo = self.echoes[torch.randint(len(self.echoes), (count,))]
        if dry:
            none = F.one_hot(torch.zeros(count, dtype=torch.long), echo.shape[1]).float()
            echo = torch.where(torch.rand(count, 1) < dry, none, echo)
        n = 1 << k
        return torch.fft.irfft(torch.fft.rfft(sound, n=n) * torch.fft.rfft(echo, n=n) * self.colour(k, count, strength), n=n)[:, :sound.shape[1]]

    @torch.no_grad()
    def batch(self, frames, count):
        n = int(round((frames - 1) * HOP)) + WINDOW + 2
        any_below = lambda m: torch.randint(m, (count,))
        rows = LEFT_OUT + any_below(len(self.m16) - LEFT_OUT)
        at = any_below((self.m16.shape[1] - n - 2 * MARGIN) // 640)
        music = self.cut(self.m16, rows, at * 640 + MARGIN, n)
        shift = torch.randint(-170, 171, (count,))  # stored values never line up with the recording
        clean = self.cut(self.m11, rows, (at * 640 + MARGIN) * 441 // 640 - int(round(SPAN * HALF)) + shift, int((frames + SPAN + 2 * 19 - 1) * HALF) + 4100)
        want = self.codes(clean, frames + SPAN)

        k = 17 if n + 16000 < (1 << 17) else 18
        y = self.room(music / rms(music), k, count, .15)
        y = y / rms(y)
        kind = torch.rand(count, 1)
        slope = torch.rand(count, 1) * 1.1
        hiss = torch.fft.irfft(torch.randn(count, (1 << (k - 1)) + 1, dtype=torch.complex64) / self.hz[k] ** slope, n=1 << k)[:, :n]
        hiss = hiss / rms(hiss)
        noise = self.cut(self.noise, any_below(len(self.noise)), any_below(self.noise.shape[1] - n), n)
        noise = noise / rms(noise)
        talk = 0
        for j in range(3):
            v = self.cut(self.speech, any_below(len(self.speech)), any_below(self.speech.shape[1] - n), n)
            talk = talk + v / rms(v) * (1. if j == 0 else (torch.rand(count, 1) < .35).float() * torch.rand(count, 1))
        talk = self.room(talk, k, count, 0, .5)
        talk = talk / rms(talk)
        z = torch.where(kind < .33, hiss, torch.where(kind < .55, noise + .1 * hiss, torch.where(kind < .85, talk + .05 * hiss, talk + noise * torch.rand(count, 1) + .1 * hiss)))
        snr = -10 + 30 * torch.rand(count, 1) ** 1.1
        return self.look(y + z / rms(z) * 10 ** (-snr / 20), frames)[:, :2].half(), want.to(torch.uint8)
