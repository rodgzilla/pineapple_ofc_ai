"""Fits the value network on search-labelled data (trainer `sgen`).

Each record is a position after a candidate move, the search's value for it,
the id of the decision it belongs to and the number of playouts behind the
value. Candidates of one decision were valued on the same deals, so besides
the plain error on each value the loss has a second term on the error of each
candidate relative to its siblings: that is the part that decides which move
the network prefers, and it is nearly free of deal-to-deal noise.

Optionally mixes in ordinary self-play records (trainer `gen`) so the network
keeps its coverage of positions the search never walks into.
"""
import argparse
import time

import numpy as np
import torch

from train import NF, SLOTS, SCALE, ValueNet, export, load_exported, permute_suits

SDT = np.dtype([("f", "<u2", SLOTS), ("q", "<f4"), ("g", "<i4"), ("n", "<f4")])
ODT = np.dtype([("f", "<u2", SLOTS), ("y", "<f4")])


class Groups:
    """Search records sorted by decision, with batch sampling by whole decisions."""

    def __init__(self, data):
        order = np.argsort(data["g"], kind="stable")
        data = data[order]
        _, start, length = np.unique(data["g"], return_index=True, return_counts=True)
        keep = length > 1  # a lone candidate says nothing about preferences
        self.start, self.length = start[keep], length[keep]
        self.feats = torch.from_numpy(data["f"].astype(np.int64))
        self.q = torch.from_numpy(data["q"] / SCALE)

    def __len__(self):
        return len(self.start)

    def batch(self, which):
        s, l = self.start[which], self.length[which]
        total = int(l.sum())
        gid = np.repeat(np.arange(len(which)), l)
        first = np.cumsum(l) - l
        idx = np.repeat(s, l) + (np.arange(total) - np.repeat(first, l))
        idx = torch.from_numpy(idx)
        return self.feats[idx], self.q[idx], torch.from_numpy(gid), len(which)


def losses(model, x, q, gid, ng):
    v = model(x)
    r = v - q
    cnt = torch.zeros(ng).index_add_(0, gid, torch.ones_like(r))
    mean = torch.zeros(ng).index_add_(0, gid, r) / cnt
    return v, (r * r).mean(), ((r - mean[gid]) ** 2).mean()


@torch.no_grad()
def evaluate(model, groups, which):
    """Value error, sibling-relative error, how often the net's favourite is the
    search's, and the search value the net gives up by its choice (points)."""
    ab = rel = 0.0
    n = agree = 0
    regret = 0.0
    for i in range(0, len(which), 8192):
        w = which[i:i + 8192]
        x, q, gid, ng = groups.batch(w)
        v, a, r = losses(model, x, q, gid, ng)
        ab += a.item() * len(q)
        rel += r.item() * len(q)
        n += len(q)
        neg = torch.full((ng,), -1e9)
        vmax = neg.clone().scatter_reduce_(0, gid, v, "amax")
        qmax = neg.clone().scatter_reduce_(0, gid, q, "amax")
        # search value of the candidate the net likes best
        pick = neg.clone().scatter_reduce_(0, gid, torch.where(v >= vmax[gid], q, neg[gid]), "amax")
        regret += (qmax - pick).sum().item() * SCALE
        agree += (pick >= qmax).sum().item()
    return ab / n * SCALE ** 2, rel / n * SCALE ** 2, agree / len(which), regret / len(which)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--search", nargs="+", required=True)
    ap.add_argument("--selfplay", nargs="*", default=[])
    ap.add_argument("--out", required=True)
    ap.add_argument("--init")
    ap.add_argument("--h", type=int, nargs=3, default=[256, 32, 32])
    ap.add_argument("--epochs", type=float, default=4)
    ap.add_argument("--groups", type=int, default=1536, help="decisions per batch")
    ap.add_argument("--lr", type=float, default=1e-3)
    ap.add_argument("--rel", type=float, default=8.0, help="weight of the sibling-relative term")
    ap.add_argument("--sp-weight", type=float, default=0.03)
    ap.add_argument("--sp-batch", type=int, default=4096)
    ap.add_argument("--sp-max", type=int, default=4_000_000)
    ap.add_argument("--eval-only", action="store_true")
    args = ap.parse_args()

    torch.manual_seed(1)
    np.random.seed(1)
    parts = []
    for i, p in enumerate(args.search):
        part = np.fromfile(p, dtype=SDT)
        # decision ids restart in every file: keep them apart
        part["g"] = np.unique(part["g"], return_inverse=True)[1] + (parts[-1]["g"].max() + 1 if parts else 0)
        parts.append(part)
    data = np.concatenate(parts)
    del parts
    groups = Groups(data)
    del data
    perm = np.random.permutation(len(groups))
    nval = min(20_000, len(groups) // 10)
    val, train = perm[:nval], perm[nval:]
    print(f"{len(groups)} decisions, {len(groups.q)} records", flush=True)

    sp_x = sp_y = None
    if args.selfplay:
        sp = np.concatenate([np.fromfile(p, dtype=ODT) for p in args.selfplay])
        if len(sp) > args.sp_max:
            sp = sp[np.random.choice(len(sp), args.sp_max, replace=False)]
        sp_x = torch.from_numpy(sp["f"].astype(np.int64))
        sp_y = torch.from_numpy(sp["y"] / SCALE)
        del sp
        print(f"{len(sp_y)} self-play records", flush=True)

    model = ValueNet(*args.h)
    if args.init:
        load_exported(model, args.init)
    fmt = lambda e: f"value err {e[0]:.3f} relative err {e[1]:.4f} agrees {100 * e[2]:.1f}% gives up {e[3]:.4f} pts"
    print("before: " + fmt(evaluate(model, groups, val)), flush=True)
    if args.eval_only:
        return

    steps = int(args.epochs * len(train) / args.groups)
    opt = torch.optim.Adam(model.parameters(), lr=args.lr)
    sched = torch.optim.lr_scheduler.OneCycleLR(opt, max_lr=args.lr, total_steps=steps, pct_start=0.1)
    t0 = time.time()
    order = np.random.permutation(train)
    pos = 0
    for step in range(steps):
        if pos + args.groups > len(order):
            order = np.random.permutation(train)
            pos = 0
        x, q, gid, ng = groups.batch(order[pos:pos + args.groups])
        pos += args.groups
        _, a, r = losses(model, permute_suits(x), q, gid, ng)
        loss = a + args.rel * r
        if sp_x is not None:
            bi = torch.randint(0, len(sp_y), (args.sp_batch,))
            loss = loss + args.sp_weight * torch.nn.functional.mse_loss(model(permute_suits(sp_x[bi])), sp_y[bi])
        opt.zero_grad(set_to_none=True)
        loss.backward()
        opt.step()
        sched.step()
        if (step + 1) % 250 == 0 or step + 1 == steps:
            print(f"step {step + 1}/{steps} " + fmt(evaluate(model, groups, val)) + f" ({time.time() - t0:.0f}s)", flush=True)
    export(model, args.out)


if __name__ == "__main__":
    main()
