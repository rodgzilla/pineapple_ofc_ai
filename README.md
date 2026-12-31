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
2. **Search.** For each move the network shortlists candidates, then the
   engine plays the rest of the hand thousands of times for each one — unseen
   cards dealt at random, both sides following the network — and keeps the
   move with the best average. All candidates face the same deals, and clearly
   worse ones are dropped early, so the time goes to the close decisions.
3. **Fantasyland.** A 14-card hand is solved exactly by trying every legal
   arrangement. When the opponent is in fantasyland the search samples hands
   they might hold and how they would set them.

The AI only ever uses information it could legitimately see: never your
discards, never your face-down fantasyland hand.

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
PYTHON=venv/bin/python training/loop.sh <run dir> <first gen> <last gen> <hands per gen>
```

The trainer can also play matches between networks, with or without search:
`trainer match --a A.bin --b B.bin --deals 2000 --modeA search:1000:256`.
