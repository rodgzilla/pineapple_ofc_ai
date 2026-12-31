"""Fits the value network on self-play data produced by the Kotlin trainer.

Each record is 32 uint16 feature indices (padded with NF) and a float32
target: the final result of the hand, in points, for the player who had just
moved. The exported file is read by ofc.engine.Net.
"""
import argparse
import struct
import time

import numpy as np
import torch
import torch.nn as nn

NF = 368
SLOTS = 32
SCALE = 10.0
MAGIC = 0x4F464331


class ValueNet(nn.Module):
    def __init__(self, h1, h2, h3):
        super().__init__()
        self.emb = nn.EmbeddingBag(NF + 1, h1, mode="sum", padding_idx=NF)
        self.b1 = nn.Parameter(torch.zeros(h1))
        self.l2 = nn.Linear(h1, h2)
        self.l3 = nn.Linear(h2, h3)
        self.l4 = nn.Linear(h3, 1)
        nn.init.normal_(self.emb.weight, std=0.1)
        with torch.no_grad():
            self.emb.weight[NF].zero_()

    def forward(self, idx):
        x = torch.relu(self.emb(idx) + self.b1)
        x = torch.relu(self.l2(x))
        x = torch.relu(self.l3(x))
        return self.l4(x).squeeze(1)


def export(model, path):
    with open(path, "wb") as f:
        h1, h2, h3 = model.b1.numel(), model.l2.out_features, model.l3.out_features
        f.write(struct.pack("<5i", MAGIC, NF, h1, h2, h3))
        w = lambda t: f.write(t.detach().cpu().numpy().astype("<f4").tobytes())
        w(model.emb.weight[:NF])
        w(model.b1)
        w(model.l2.weight.t().contiguous())
        w(model.l2.bias)
        w(model.l3.weight.t().contiguous())
        w(model.l3.bias)
        w(model.l4.weight.reshape(-1))
        w(model.l4.bias)


def load_exported(model, path):
    """Loads an exported net. If the model is wider than the file, the extra
    units start with zero outgoing weights, so the function is unchanged and
    training can continue from where the smaller net left off."""
    raw = open(path, "rb").read()
    magic, nf, h1, h2, h3 = struct.unpack_from("<5i", raw)
    assert magic == MAGIC and nf == NF
    m1, m2, m3 = model.b1.numel(), model.l2.out_features, model.l3.out_features
    assert h1 <= m1 and h2 <= m2 and h3 <= m3
    a = np.frombuffer(raw, dtype="<f4", offset=20)
    pos = 0

    def take(*shape):
        nonlocal pos
        n = int(np.prod(shape))
        t = torch.from_numpy(a[pos:pos + n].copy()).reshape(*shape)
        pos += n
        return t

    with torch.no_grad():
        model.emb.weight[:NF, :h1] = take(NF, h1)
        model.b1[:h1] = take(h1)
        w2 = take(h1, h2).t()
        model.l2.weight[:, h1:] = 0
        model.l2.weight[:h2, :h1] = w2
        if m2 > h2:
            model.l2.weight[h2:, :h1] *= 0.5
        model.l2.bias[:h2] = take(h2)
        w3 = take(h2, h3).t()
        model.l3.weight[:, h2:] = 0
        model.l3.weight[:h3, :h2] = w3
        model.l3.bias[:h3] = take(h3)
        model.l4.weight[:, h3:] = 0
        model.l4.weight[:, :h3] = take(1, h3)
        model.l4.bias.copy_(take(1))


def permute_suits(idx):
    """Random suit relabelling per sample: the game is symmetric under it."""
    b = idx.shape[0]
    perm = torch.argsort(torch.rand(b, 4), dim=1)
    is_card = idx < 364
    suit = idx % 4
    new_suit = torch.gather(perm, 1, suit)
    return torch.where(is_card, idx - suit + new_suit, idx)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--data", nargs="+", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--init")
    ap.add_argument("--h", type=int, nargs=3, default=[256, 32, 32])
    ap.add_argument("--epochs", type=float, default=2)
    ap.add_argument("--batch", type=int, default=8192)
    ap.add_argument("--lr", type=float, default=2e-3)
    ap.add_argument("--max-samples", type=int, default=0)
    args = ap.parse_args()

    dt = np.dtype([("f", "<u2", SLOTS), ("y", "<f4")])
    parts = [np.fromfile(p, dtype=dt) for p in args.data]
    data = np.concatenate(parts) if len(parts) > 1 else parts[0]
    if args.max_samples and len(data) > args.max_samples:
        data = data[np.random.choice(len(data), args.max_samples, replace=False)]
    n = len(data)
    feats = torch.from_numpy(data["f"].astype(np.int64))
    ys = torch.from_numpy(data["y"] / SCALE)
    del data, parts
    nval = min(200_000, n // 20)
    perm = torch.randperm(n)
    val_i, train_i = perm[:nval], perm[nval:]
    print(f"{n} samples, target std {ys.std() * SCALE:.2f} points", flush=True)

    model = ValueNet(*args.h)
    if args.init:
        load_exported(model, args.init)
    steps = int(args.epochs * len(train_i) / args.batch)
    opt = torch.optim.Adam(model.parameters(), lr=args.lr)
    sched = torch.optim.lr_scheduler.OneCycleLR(opt, max_lr=args.lr, total_steps=steps, pct_start=0.05)
    t0 = time.time()
    order = train_i[torch.randperm(len(train_i))]
    pos = 0
    run = 0.0
    for step in range(steps):
        if pos + args.batch > len(order):
            order = train_i[torch.randperm(len(train_i))]
            pos = 0
        bi = order[pos:pos + args.batch]
        pos += args.batch
        x = permute_suits(feats[bi])
        loss = nn.functional.mse_loss(model(x), ys[bi])
        opt.zero_grad(set_to_none=True)
        loss.backward()
        opt.step()
        sched.step()
        run = loss.item() if step == 0 else 0.99 * run + 0.01 * loss.item()
        if (step + 1) % 500 == 0 or step + 1 == steps:
            with torch.no_grad():
                vl = 0.0
                for i in range(0, nval, 65536):
                    j = val_i[i:i + 65536]
                    vl += nn.functional.mse_loss(model(feats[j]), ys[j], reduction="sum").item()
            print(f"step {step + 1}/{steps} train {run * SCALE**2:.3f} val {vl / nval * SCALE**2:.3f} "
                  f"({time.time() - t0:.0f}s)", flush=True)
    export(model, args.out)


if __name__ == "__main__":
    main()
