# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright (C) 2026 zickrian
"""net.py [EPOCHS]: teaches the small network of `spot.rs` with the examples, keeps the best on speakers it has not heard,
and writes its numbers where `spot.rs` reads them."""

import glob
import sys
import time
from pathlib import Path

import numpy as np
import torch
import torch.nn.functional as F
from torch import nn

from sound import WORK

BINARY = Path(__file__).parents[2] / "crates/island-daemon/src/device/momo-niro.bin"
WIDE, BACK, TAPS, BANDS = 64, (1, 2, 4, 8, 4), 5, 40


class Net(nn.Module):
    """A score every 20 ms; looks 1.6 s back and never ahead."""

    def __init__(self):
        super().__init__()
        self.first = nn.Conv1d(BANDS, WIDE, TAPS, stride=2)
        self.first_norm = nn.BatchNorm1d(WIDE)
        self.look = nn.ModuleList(nn.Conv1d(WIDE, WIDE, TAPS, dilation=back, groups=WIDE, bias=False) for back in BACK)
        self.mix = nn.ModuleList(nn.Conv1d(WIDE, WIDE, 1) for _ in BACK)
        self.norm = nn.ModuleList(nn.BatchNorm1d(WIDE) for _ in BACK)
        self.score = nn.Conv1d(WIDE, 1, 1)
        self.drop = nn.Dropout1d(0.1)

    def forward(self, bands):  # examples, frames, bands (bytes, 64 to 1)
        x = F.relu(self.first_norm(self.first(F.pad(bands.float().transpose(1, 2) / 64, (TAPS - 1, 0)))))
        for look, mix, norm, back in zip(self.look, self.mix, self.norm, BACK):
            x = x + F.relu(norm(mix(look(F.pad(x, ((TAPS - 1) * back, 0))))))
        return self.score(self.drop(x))[:, 0]

    @torch.no_grad()
    def numbers(self):
        """The normalisation folded into the weights, in the order `spot.rs` takes them."""

        def fold(layer, norm):
            scale = norm.weight / torch.sqrt(norm.running_var + norm.eps)
            return layer.weight * scale[:, None, None], (layer.bias - norm.running_mean) * scale + norm.bias

        weight, bias = fold(self.first, self.first_norm)
        parts = [weight.permute(2, 1, 0), bias]
        for look, mix, norm in zip(self.look, self.mix, self.norm):
            weight, bias = fold(mix, norm)
            parts += [look.weight[:, 0].T, weight[:, :, 0].T, bias]
        parts += [self.score.weight[0, :, 0], self.score.bias]
        return np.concatenate([part.contiguous().numpy().ravel() for part in parts]).astype("<f4")


def times(ends, frames, early=0.03, late=0.35):
    """Which scores may say "now" (from just before the name's end to a little after), and which may not."""
    at = (2 * torch.arange(frames) * 160 + 400) / 16_000
    end = ends[:, None] / 16_000
    return (at >= end - early) & (at <= end + late), (at < end - 0.45) | (at > end + 0.9)


def split(scores, ends):
    """The best score of each name, and every score that should be low."""
    now, never = times(ends, scores.shape[1])
    named = ends > 0
    names = scores[named].masked_fill(~now[named], -99).max(1)[0]
    return names, torch.cat([scores[~named], scores[named].masked_fill(~never[named], -20)])


def load(what):
    files = [np.load(file) for file in sorted(glob.glob(str(WORK / f"{what}_*.npz")))]
    return [torch.tensor(np.concatenate([file[key] for file in files])) for key in ("bands", "ends")]


if __name__ == "__main__":
    epochs, batch = int(sys.argv[1]) if len(sys.argv) > 1 else 20, 256
    torch.manual_seed(1)
    (bands, ends), (check, check_ends) = load("learn"), load("check")
    net = Net()
    steps = len(bands) // batch
    optimizer = torch.optim.AdamW(net.parameters(), lr=3e-3, weight_decay=1e-2)
    schedule = torch.optim.lr_scheduler.OneCycleLR(optimizer, 3e-3, total_steps=epochs * steps, pct_start=0.15)
    best = 1.0
    for epoch in range(epochs):
        net.train()
        began, total = time.time(), 0.0
        for chosen in torch.randperm(len(bands))[: steps * batch].view(steps, batch):
            x = bands[chosen]
            band = int(torch.randint(0, BANDS - 4, ()))
            x[torch.rand(batch) < 0.3, :, band : band + 5] = 0
            at = int(torch.randint(0, 300, ()))
            x[torch.rand(batch) < 0.3, at : at + int(torch.randint(3, 13, ()))] = 0
            names, others = split(net(x), ends[chosen])
            loss = F.softplus(-names).mean() + F.softplus(others.max(1)[0]).mean() + F.softplus(others).mean()
            optimizer.zero_grad()
            loss.backward()
            nn.utils.clip_grad_norm_(net.parameters(), 2)
            optimizer.step()
            schedule.step()
            total += loss.item()
        net.eval()
        with torch.no_grad():
            parts = [split(net(check[i : i + 512]), check_ends[i : i + 512]) for i in range(0, len(check), 512)]
        names, others = torch.cat([part[0] for part in parts]), torch.cat([part[1].max(1)[0] for part in parts])
        missed = (names < torch.quantile(others, 0.995)).float().mean().item()
        print(f"{epoch}: loss {total / steps:.4f}, {missed:.1%} missed with 1 in 200 wrong, {time.time() - began:.0f} s", flush=True)
        if missed <= best:
            best = missed
            torch.save(net.state_dict(), WORK / "net.pt")
            net.numbers().tofile(BINARY)
