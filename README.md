# Pineapple Open-Face Chinese Poker — practice app and AI

An Android app for practising heads-up Pineapple OFC against a strong
computer opponent. Everything runs on the phone: there is no server.

## Layout

| Path | What it is |
| --- | --- |
| `android/engine` | Pure-Kotlin game engine and AI (no Android dependencies) |
| `android/app` | The Android app (Jetpack Compose) |
| `android/trainer` | Command-line self-play generator and match runner |
| `training/` | PyTorch script and loop that train the value network |
| `src/`, `tests/`, `run_web.py` | The earlier Python/Flask prototype (kept for reference) |

## Rules implemented

- Heads-up Pineapple: five cards on the first street, then four streets of
  three cards (place two, discard one). The first player alternates each hand.
- Scoring: 1 point per row, 3 extra for a scoop, plus royalties. A fouled hand
  loses 6 points plus the opponent's royalties.
- Royalties — bottom: straight 2, flush 4, full house 6, quads 10, straight
  flush 15, royal 25. Middle: trips 2, then double the bottom values. Top:
  66 = 1 up to AA = 9, 222 = 10 up to AAA = 22.
- Fantasyland: QQ or better on top without fouling gives 14 cards next hand
  (set 13, discard one, face down). Stay in with trips on top or quads or
  better on the bottom.

## How the AI works

1. **Value network.** A small network scores a position right after a player
   has placed cards: the expected result of the hand in points, including the
   value of reaching fantasyland. Inputs are which card sits in which row for
   both players, plus the player's own discards. It was trained from scratch
   by self-play (`training/loop.sh`): play games with the current network,
   label every position with how the hand ended, fit the next network, repeat.
   It was then refined on the search's own judgement (`training/sloop.sh`):
   hands are played with the search choosing every move, every candidate the
   search compared is recorded with its value, and the network is fitted to
   those values — above all to the differences between candidates of the
   same decision, which were measured on the same deals and so carry very
   little noise.
2. **Search.** For each move the network shortlists candidates, then the
   engine plays the rest of the hand thousands of times for each one — unseen
   cards dealt at random, both sides following the network — and keeps the
   move with the best average. All candidates face the same deals, and clearly
   worse ones are dropped early, so the time goes to the close decisions.
   The end of the hand is not sampled: once only the last player's final
   draw remains, the result is the exact average over every possible draw
   with the best placement for each, and the move before that is chosen by
   the same exact calculation instead of by the network.
3. **Fantasyland.** A 14-card hand is solved exactly by trying every legal
   arrangement. When the opponent is in fantasyland the search samples hands
   they might hold and how they would set them.

The AI only ever uses information it could legitimately see: never your
discards, never your face-down fantasyland hand.

### Training mode (puzzles)

"Training" in the app prepares a set of 5, 10 or 20 find-the-best-move
puzzles before showing the first one. Each position comes from a hand in
which both sides played the search's choice on every earlier street. The
position is then analysed much more deeply than in normal play (up to 6000
full-hand rollouts per candidate, wider shortlist, stricter elimination).
A position is kept only if every alternative is either clearly worse than
the best move (at least 0.4 points and three standard errors behind) or
within 0.15 points of it, in which case it also counts as correct. Positions
that are ambiguous, or where the best move is obvious (runner-up more than
3 points behind), are discarded. `trainer puzzles` prints sample puzzles.

Last-street puzzles (you act first, the opponent has one draw to come) are
solved exactly: every legal move is valued over every possible draw, so
there is no sampling error and the margins are tighter (0.02 / 0.2 points).

After you answer, the app explains the best move. The explanation is built
from the playouts themselves, with fixed sentence templates and no language
model: for the best move and for yours it records how each row ended, how
often the hand fouled or reached fantasyland, and how the points split into
royalties, row points, foul penalties and fantasyland. It then reports what
the best move is building row by row and which of those components account
for the difference, largest first.

### Measured strength

All matches are duplicate (every deal played twice with seats swapped).

| Comparison | Result |
| --- | --- |
| Each training generation vs the previous one | steady gains for ~25 generations, then flattening |
| Search (64 rollouts per candidate) vs the bare network | +0.6 ± 0.3 points/hand |
| Search (256 rollouts per candidate) vs the bare network | +1.3 ± 0.3 points/hand |
| Search with exact endings vs without, 128 rollouts each, 1500 deals | +0.19 ± 0.19 points/hand |
| Network refined on search results (16 generations) vs before, no search, 20000 deals | +1.30 ± 0.06 points/hand |
| The same after 4 generations, both sides with search (128 rollouts each), 1640 deals | +0.28 ± 0.18 points/hand |
| Generation 10 vs generation 4, both sides with search (128 rollouts each), 1600 deals | +0.53 ± 0.19 points/hand |
| Generation 16 vs generation 10, both sides with search (128 rollouts each), 1600 deals | +0.30 ± 0.19 points/hand |

With 256 rollouts the AI reaches fantasyland on about 28% of hands and fouls
about 24%. More thinking time means more rollouts, so the "thinking time"
setting in the app is a real strength dial. The value of being in fantasyland
was measured from self-play at roughly 11–12 points and is used as the bonus
for reaching it.

The refinement on search results has run for sixteen generations of 15,000
search-played hands each (about an hour per generation on four cores). The
gain without search per generation was +0.29, +0.11, +0.09, +0.05, +0.05,
0.00, +0.10, +0.06, +0.11, +0.14, +0.09, +0.07, +0.02, +0.02, +0.11 and
+0.01 points/hand (each ± 0.03–0.04), so the gains were becoming uneven
but had not clearly stopped when this network was taken. Fitting the plain values
alone gave only +0.05 on the first data; the gain comes from fitting the
differences between candidates of the same decision. The improvement also
holds with search on both sides, where it is smaller than without search
but clearly positive.

Further measurements (`trainer regret`, `trainer quality`, `trainer agree`):

- On the second-to-last move of a hand the network alone is not optimal 4.7%
  of the time and gives up 0.10 points on average; the exact calculation
  removes that.
- The exact endings cost about 1.7x per rollout. At equal thinking time the
  moves chosen with and without them are equally good within noise, so in
  play the gain is marginal; the benefit is in late-street analysis.
- An inner search (the searching player's next move inside each rollout
  chosen by a small search, `Searcher.nested`) was tried and is left off:
  at up to 32 inner rollouts it never changed a deep analysis's choice by
  more than 0.2 points, at many times the cost.

Known limits: the network is small and was trained for a few hours on four
CPU cores; it has not been tested against expert humans or commercial
solvers. `training/sloop.sh` continues from any saved network if you want to
train it further.

## Building

```
cd android
./gradlew :engine:test            # engine unit tests (no Android SDK needed)
./gradlew :app:assembleRelease    # APK in app/build/outputs/apk/release/
```

The GitHub workflow in `.github/workflows/android.yml` runs both and uploads
the APK as a build artifact.

## Retraining

```
cd android && ./gradlew :trainer:installDist
python3 -m venv venv && venv/bin/pip install torch numpy
# from scratch, by self-play:
PYTHON=venv/bin/python training/loop.sh <run dir> <first gen> <last gen> <hands per gen>
# refine an existing network on search results
# (needs <run dir>/r<first gen>.bin and <run dir>/t0.bin, e.g. the app's net.bin and tables.bin):
PYTHON=venv/bin/python training/sloop.sh <run dir> <first gen> <last gen> <hands per gen>
```

The trainer can also play matches between networks, with or without search:
`trainer match --a A.bin --b B.bin --deals 2000 --modeA search:1000:256`.
