#!/usr/bin/env bash
# Khoa dong nam o dau: 1 dong va 1 trieu dong, WAL, read-only, va database bi kill giua chung.
cd "$(dirname "$0")"
mkdir -p results
psql() { docker compose exec -T postgres psql -X -U demo -d demo "$@"; }
{
psql -q <<'SQL'
SET client_min_messages = warning;
DROP TABLE IF EXISTS big;
CREATE TABLE big (id int PRIMARY KEY, val int NOT NULL, note text NOT NULL);
INSERT INTO big SELECT n, 0, repeat('x', 60) FROM generate_series(1, 1000000) n;
VACUUM (FREEZE, ANALYZE) big;
SQL
echo "== Bang big"
psql <<'SQL'
SELECT count(*) AS so_dong, pg_relation_size('big') / 8192 AS so_page, pg_size_pretty(pg_relation_size('big')) AS dung_luong FROM big;
SQL
for rows in 1 1000000; do
  for fpi in on off; do
    echo "== Khoa $rows dong, full_page_writes $([ $fpi = on ] && echo 'sau CHECKPOINT' || echo 'khong CHECKPOINT truoc')"
    { [ $fpi = on ] && echo "CHECKPOINT;"
      cat <<SQL
\timing on
BEGIN;
EXPLAIN (ANALYZE, BUFFERS, WAL, COSTS OFF, TIMING OFF, SUMMARY OFF) SELECT id FROM big WHERE id <= $rows;
EXPLAIN (ANALYZE, BUFFERS, WAL, COSTS OFF, TIMING OFF, SUMMARY OFF) SELECT id FROM big WHERE id <= $rows FOR UPDATE;
SELECT count(*) FILTER (WHERE locktype IN ('tuple')) AS lock_theo_dong, count(*) AS tong_pg_locks FROM pg_locks WHERE pid = pg_backend_pid();
SELECT locktype, relation::regclass AS rel, mode FROM pg_locks WHERE pid = pg_backend_pid() ORDER BY 1, 2;
COMMIT;
SQL
    } | psql
  done
done
echo "== Sau COMMIT: bao nhieu dong con xmax, va co ai bi chan khong"
psql <<'SQL'
\timing on
SELECT count(*) AS dong_con_xmax FROM big WHERE xmax::text <> '0';
SELECT count(*) AS dong_dang_bi_khoa FROM pgrowlocks('big');
SQL
echo "== ROLLBACK sau khi khoa 1 trieu dong"
psql <<'SQL'
\timing on
BEGIN;
SELECT count(*) FROM (SELECT id FROM big FOR UPDATE) t;
ROLLBACK;
SQL
echo "== FOR UPDATE trong transaction read-only"
psql <<'SQL'
\set VERBOSITY verbose
BEGIN READ ONLY;
SELECT id FROM big WHERE id = 1 FOR UPDATE;
ROLLBACK;
SQL
echo "== Kill -9 database khi dang giu khoa"
psql -q < schema.sql
( psql -q <<'SQL'
BEGIN;
SELECT id FROM invoices WHERE id = 2 FOR UPDATE;
SELECT pg_current_xact_id();
CHECKPOINT;
SELECT pg_sleep(60);
SQL
) 2>&1 &
sleep 4
psql -c "SELECT id, xmax FROM invoices ORDER BY id" -c "SELECT id FROM invoices WHERE id = 2 FOR UPDATE NOWAIT"
docker compose kill -s KILL postgres 2>/dev/null
wait
docker compose up -d --wait 2>/dev/null
echo "-- khoi dong lai xong"
psql -c "SELECT id, xmax FROM invoices ORDER BY id" -c "SELECT id FROM invoices WHERE id = 2 FOR UPDATE NOWAIT"
} 2>&1 | tee results/storage.txt
