#!/usr/bin/env bash
# bash run.sh            chay moi kich ban trong scenarios/
# bash run.sh 01 05      chay kich ban co ten bat dau bang 01, 05
cd "$(dirname "$0")"
mkdir -p results
docker compose exec -T postgres sh -c 'cat > /tmp/play.sh' < play.sh
psql() { docker compose exec -T postgres psql -X -q -U demo -d demo "$@"; }
for f in scenarios/*.txt; do
  name=$(basename "$f" .txt)
  if [ $# -gt 0 ]; then
    hit=0; for p in "$@"; do case $name in "$p"*) hit=1 ;; esac; done
    [ $hit = 1 ] || continue
  fi
  psql < schema.sql
  echo "== $name"
  docker compose exec -T -e STEP="${STEP:-0.4}" postgres sh -c "bash /tmp/play.sh" < "$f" \
    | grep -vE "SET application_name|^\[[A-Z]\] (SET|Timing is on\.|.timing on)$|^\[[A-Z]\]$" | tee "results/$name.txt"
done
