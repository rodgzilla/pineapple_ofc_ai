#!/bin/bash
# Self-play improvement loop: generate games with the current net, fit the next one.
# usage: loop.sh <run dir> <first gen> <last gen> <hands per gen> [h1 h2 h3]
set -eo pipefail
RUN=$1; FROM=$2; TO=$3; HANDS=$4
H="${5:-256} ${6:-32} ${7:-32}"
HERE=$(cd "$(dirname "$0")" && pwd)
T=$HERE/../android/trainer/build/install/trainer/bin/trainer
PY=${PYTHON:-python3}
FV=${FV:-8}
SOFT=${SOFT:-0.2}
WINDOW=${WINDOW:-4}
for g in $(seq $FROM $TO); do
  p=$((g-1))
  TAB=none; [ -f $RUN/t$p.bin ] && TAB=$RUN/t$p.bin
  echo "=== gen $g: self-play with n$g"
  $T gen --hands $HANDS --net $RUN/n$g.bin --tables $TAB --temp $SOFT --flprob ${FLPROB:-0.08} --fv $FV \
     --seed $g --out $RUN/d$g.bin --tablesOut $RUN/t$g.bin 2>&1 | grep -v "^Picked"
  DATA=""
  for w in $(seq $((g-WINDOW+1)) $g); do [ -f $RUN/d$w.bin ] && DATA="$DATA $RUN/d$w.bin"; done
  $PY $HERE/train.py --data $DATA --out $RUN/n$((g+1)).bin --h $H --epochs ${EPOCHS:-2} ${INIT:+--init $RUN/n$g.bin} 2>&1 | tail -2
  $T match --a $RUN/n$((g+1)).bin --b $RUN/n$g.bin --tables $RUN/t$g.bin --deals 20000 --fv $FV 2>&1 | grep -v "^Picked"
  rm -f $RUN/d$((g-WINDOW+1)).bin
done
