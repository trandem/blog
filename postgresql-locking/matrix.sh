#!/usr/bin/env bash
# Bang xung dot cua bon che do row lock: session A giu, session B xin NOWAIT tren cung dong.
cd "$(dirname "$0")"
mkdir -p results
psql() { docker compose exec -T postgres psql -X -q -U demo -d demo "$@"; }
psql < schema.sql
modes=("KEY SHARE" "SHARE" "NO KEY UPDATE" "UPDATE")
{
printf '%-15s' 'giu \ xin'; printf '| %-14s' "${modes[@]}"; echo
for held in "${modes[@]}"; do
  ( echo "BEGIN; SELECT 1 FROM shops WHERE id = 20 FOR $held; SELECT pg_sleep(6);" | psql -At >/dev/null ) &
  sleep 1.5
  printf '%-15s' "$held"
  for want in "${modes[@]}"; do
    if echo "SELECT 1 FROM shops WHERE id = 20 FOR $want NOWAIT;" | psql -At -v ON_ERROR_STOP=1 >/dev/null 2>&1; then r='duoc'; else r='CHO'; fi
    printf '| %-14s' "$r"
  done
  echo; wait
done
} | tee results/matrix.txt
