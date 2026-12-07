#!/usr/bin/env bash
# bash load.sh fk | order : chay tai bang pgbench, dem deadlock. Moi ca chay 2 lan.
cd "$(dirname "$0")"
mkdir -p results
psql() { docker compose exec -T postgres psql -X -q -U demo -d demo "$@"; }
docker compose exec -T postgres sh -c 'mkdir -p /tmp/load && tar -xf - -C /tmp/load' < <(tar -cf - -C load .)
bench() {  # nhan, tham so pgbench
  local label=$1; shift
  docker compose exec -T postgres sh -c "pgbench -n -U demo -d demo --failures-detailed $* 2>/dev/null" \
    | awk -v l="$label" '/number of transactions actually processed/{ok=$6} /^number of deadlock failures/{dl=$5} /^tps/{t=$3} /number of failed/{f=$5}
        END{split(ok,a,"/"); printf "%-45s | thanh cong %6s | deadlock %5s | tps %s\n", l, a[1], dl, t}'
}
case $1 in
  fk)
    for run in 1 2; do for f in load/fk-[0-9]*.sql; do
      psql < schema.sql; psql < load/fk-setup.sql
      bench "$(basename "$f" .sql) (lan $run)" -c 8 -j 4 -t 100 -f "/tmp/$f"
    done; done ;;
  order)
    one() { psql < load/order-setup.sql; bench "$@"; psql -At -c "SELECT '    kiem tra: tong qty / 50 = ' || sum(qty) / 50 FROM stock"; }
    N=${N:-25}
    for run in 1 2; do
      one "UPDATE theo shop_id (lan $run)" -c 8 -j 4 -t $N -f /tmp/load/order-by-shop.sql
      one "UPDATE theo id IN (lan $run)" -c 8 -j 4 -t $N -f /tmp/load/order-by-id.sql
      one "tron hai cau (lan $run)" -c 8 -j 4 -t $N -f /tmp/load/order-by-id.sql -f /tmp/load/order-by-shop.sql
      one "shop_id, SELECT ORDER BY id khoa truoc (lan $run)" -c 8 -j 4 -t $N -f /tmp/load/order-by-shop-fixed.sql
      one "shop_id, khoa truoc trong CTE (lan $run)" -c 8 -j 4 -t $N -f /tmp/load/order-by-shop-cte.sql
      one "tron hai cau, khoa truoc (lan $run)" -c 8 -j 4 -t $N -f /tmp/load/order-by-id-fixed.sql -f /tmp/load/order-by-shop-fixed.sql
    done ;;
esac | tee "results/load-$1.txt"
