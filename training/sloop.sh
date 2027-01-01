#!/bin/bash
# Search-improvement loop: play hands with the search choosing every move,
# fit the next network to the search's values, repeat.
# usage: sloop.sh <run dir> <first gen> <last gen> <hands per gen>
# Expects <run dir>/r<first gen>.bin (network) and <run dir>/t0.bin (row tables).
set -eo pipefail
RUN=$1; FROM=$2; TO=$3; HANDS=$4
HERE=$(cd "$(dirname "$0")" && pwd)
T=${TRAINER:-$HERE/../android/trainer/build/install/trainer/bin/trainer}
PY=${PYTHON:-python3}
FV=${FV:-11}
WINDOW=${WINDOW:-3}
BASE=${BASE:-$RUN/r$FROM.bin}
for g in $(seq $FROM $TO); do
  p=$((g-1))
  TAB=$RUN/t0.bin; [ -f $RUN/t$p.bin ] && TAB=$RUN/t$p.bin
  echo "=== gen $g $(date +%H:%M)"
  if [ ! -f $RUN/s$g.done ]; then
    $T sgen --net $RUN/r$g.bin --tables $TAB --fv $FV --hands $HANDS --seed $((100+g)) \
       --seeds ${SEEDS:-32} --out $RUN/s$g.bin 2>&1 | tail -4
    touch $RUN/s$g.done
  fi
  # ordinary self-play with the same net: keeps coverage, refreshes the row tables
  $T gen --hands ${SPHANDS:-60000} --net $RUN/r$g.bin --tables $TAB --temp 0.2 --flprob 0.08 --fv $FV \
     --seed $g --out $RUN/o$g.bin --tablesOut $RUN/t$g.bin 2>&1 | tail -3
  DATA=""
  for w in $(seq $((g-WINDOW+1)) $g); do [ -f $RUN/s$w.bin ] && DATA="$DATA $RUN/s$w.bin"; done
  (cd $HERE && $PY train_search.py --search $DATA --selfplay $RUN/o$g.bin --init $RUN/r$g.bin \
     --out $RUN/r$((g+1)).bin --rel ${REL:-30} --groups 256 --epochs ${EPOCHS:-6} 2>&1 | grep -E "^before|decisions" ; \
   $PY train_search.py --search $RUN/s$g.bin --init $RUN/r$((g+1)).bin --out /dev/null --eval-only 2>&1 | grep before | sed 's/before/after (all of this gen, partly seen)/')
  $T match --a $RUN/r$((g+1)).bin --b $RUN/r$g.bin --tables $RUN/t$g.bin --deals 20000 --fv $FV 2>&1 | grep "A vs B" | tail -1 | sed "s/^/vs previous: /"
  $T match --a $RUN/r$((g+1)).bin --b $BASE --tables $RUN/t$g.bin --deals 20000 --fv $FV 2>&1 | grep "A vs B" | tail -1 | sed "s/^/vs start:    /"
  rm -f $RUN/o$g.bin
done
echo "=== finished $(date +%H:%M)"
