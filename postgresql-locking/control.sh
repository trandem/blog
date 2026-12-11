#!/usr/bin/env bash
# Thi nghiem doi chung cho cau "UPDATE stock SET qty = qty + 1 WHERE shop_id = ?" tu deadlock.
# Gia thuyet: deadlock vi (1) dong doi cho vat ly sau UPDATE va (2) cau lenh khoa dong theo vi tri vat ly.
#   K1 bitmap    : mac dinh, Bitmap Heap Scan, khoa theo vi tri vat ly            -> du doan: CO deadlock
#   K2 index-tid : Index Scan tren (shop_id); cac dong cung shop xep theo vi tri  -> du doan: CO deadlock
#   K3 index-id  : Index Scan tren (shop_id, id); cac dong cung shop xep theo id  -> du doan: KHONG deadlock, du dong van doi cho
#   K4 bitmap, chua trong page (fillfactor 10): dong it doi cho                   -> du doan: IT deadlock
#   K5 khoa truoc bang SELECT ... ORDER BY id FOR NO KEY UPDATE                   -> du doan: KHONG deadlock
cd "$(dirname "$0")"
mkdir -p results
RUNS=${RUNS:-5}
psql() { docker compose exec -T postgres psql -X -q -U demo -d demo "$@"; }
docker compose exec -T postgres sh -c 'mkdir -p /tmp/load && tar -xf - -C /tmp/load' < <(tar -cf - -C load .)
one() {  # nhan, fillfactor, script, index, PGOPTIONS
  psql < load/order-setup.sql
  psql -c "DROP INDEX idx_stock_shop" -c "CREATE INDEX idx_stock_shop ON stock ($4)" -c "ALTER TABLE stock SET (fillfactor = $2)" -c "VACUUM FULL stock" -c "ANALYZE stock" -c "SELECT pg_stat_reset_single_table_counters('stock'::regclass)" >/dev/null
  local plan out
  plan=$(docker compose exec -T -e PGOPTIONS="$5" postgres psql -X -q -At -U demo -d demo -c "EXPLAIN (COSTS OFF) UPDATE stock SET qty = qty + 1 WHERE shop_id = 2" | sed -n 2p | sed 's/ *-> *//; s/ on stock//')
  out=$(docker compose exec -T -e PGOPTIONS="$5" postgres sh -c "pgbench -n -U demo -d demo --failures-detailed -c 8 -j 4 -t 25 -f /tmp/load/$3 2>/dev/null")
  sleep 1
  printf '%-22s | %-38s | deadlock %3s/200 | tps %5s | %s\n' "$1" "$plan" "$(echo "$out" | awk '/^number of deadlock failures/{print $5}')" "$(echo "$out" | awk '/^tps/{printf "%.0f", $3}')" "$(psql -At -c "SELECT 'dong sang page khac: ' || n_tup_newpage_upd FROM pg_stat_user_tables WHERE relname = 'stock'")"
}
NOBM="-c enable_bitmapscan=off -c enable_seqscan=off"
{
for r in $(seq 1 $RUNS); do
  one "K1 bitmap (lan $r)" 100 order-by-shop.sql "shop_id" ""
  one "K2 index-tid (lan $r)" 100 order-by-shop.sql "shop_id" "$NOBM"
  one "K3 index-id (lan $r)" 100 order-by-shop.sql "shop_id, id" "$NOBM"
  one "K4 fillfactor 10 (lan $r)" 10 order-by-shop.sql "shop_id" ""
  one "K5 ORDER BY id (lan $r)" 100 order-by-shop-fixed.sql "shop_id" ""
done
} | tee results/control.txt
