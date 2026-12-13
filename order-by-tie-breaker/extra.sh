#!/usr/bin/env bash
# Phep do phu cho bai. Cach chay: xem README.md.
cd "$(dirname "$0")"; source lib.sh
load() { (echo "SET @rows=1000000, @ties=50;"; cat schema-mysql.sql) | my >/dev/null; pg -v rows=1000000 -v ties=50 < schema-pg.sql 2>/dev/null; }
job() { awk -v t="$1" '{n++; g+=$2; if(!($1 in s)) d++; s[$1]=1} END{split(t,a,"\t"); printf "bang %d don, tong %.0f | nhan %d dong, %d don khac nhau, sot %d | tong cong duoc %.0f, lech %.0f\n",a[1],a[2],n,d,a[1]-d,g,g-a[2]}'; }
walk() { for ((p=0; p*$2<$1; p++)); do echo "SELECT id, total, status, created_at, note FROM orders $3 LIMIT $2 OFFSET $((p*$2));"; done; }
both() { # <size> <where> <order by>
  local q="SELECT COUNT(*), SUM(total) FROM orders $2" t
  t=$(echo "$q" | my); echo "MySQL      | $3 | $(walk ${t%%$'\t'*} $1 "$2 ORDER BY $3" | my | job "$t")"
  t=$(pg -c "$q");     echo "PostgreSQL | $3 | $(walk ${t%%$'\t'*} $1 "$2 ORDER BY $3" | pg | job "$t")"; }
load
echo "### A. Job dong bo don doi trong dem cua shop 7, 100 don mot trang"
for o in "updated_at" "updated_at, id"; do both 100 "WHERE shop_id = 7 AND updated_at >= '2027-01-01'" "$o"; done
echo "### B. Job lat het don cua shop 7, 500 don mot trang"
for o in "updated_at DESC" "updated_at DESC, id DESC"; do both 500 "WHERE shop_id = 7" "$o"; done
echo "### C. Chay 20 lan cung cau trang 1, dem so ket qua khac nhau"
Q="WHERE shop_id IN (7, 8, 9) ORDER BY created_at DESC LIMIT 20"
echo "MySQL: $(for i in $(seq 20); do echo "SELECT * FROM orders $Q" | my | md5sum; done | sort -u | wc -l), PostgreSQL: $(for i in $(seq 20); do pg -c "SELECT * FROM orders $Q" | md5sum; done | sort -u | wc -l)"
echo "### D. Co index (created_at), MySQL lat trang sau, 330 don mot trang, 60 trang"
echo "CREATE INDEX idx_created ON orders (created_at)" | my; pg -c "CREATE INDEX idx_created ON orders (created_at)"
for o in 5000 6000 7000 8000 9000 10000; do echo "offset $o: $(echo "EXPLAIN FORMAT=TREE SELECT * FROM orders ORDER BY created_at DESC LIMIT 330 OFFSET $o" | my -r | grep -oE 'Index scan on orders using idx_created|Table scan on orders')"; done
for o in "created_at DESC" "created_at DESC, id DESC"; do echo "MySQL | $o | $(raw 60 330 "ORDER BY $o" | my | tally 330)"; done
echo "### E. Co index (created_at), UPDATE status 5 don giua trang 1 va trang 2"
upd() { echo "SELECT id FROM orders ORDER BY $1 LIMIT 20;"; echo "UPDATE orders SET status = '$2' WHERE id IN (999955, 999960, 999965, 999970, 999972);"; echo "SELECT id FROM orders ORDER BY $1 LIMIT 20 OFFSET 20;"; echo "SELECT id FROM orders ORDER BY $1 LIMIT 10 OFFSET 40;"; }
echo "MySQL      | $(upd "created_at DESC" SHIPPED | my | tally 20)"
echo "PostgreSQL | $(upd "created_at DESC" SHIPPED | pg | tally 20)"
echo "PostgreSQL | them id | $(upd "created_at DESC, id DESC" DONE | pg | tally 20)"
load
echo "### F. PostgreSQL, LIMIT 1 truoc va sau khi them index (shop_id, updated_at)"
L="SELECT id, total FROM orders WHERE shop_id = 7 ORDER BY updated_at DESC LIMIT 1"
pg -c "$L"; pg -c "CREATE INDEX idx_shop_updated ON orders (shop_id, updated_at)" -c "VACUUM ANALYZE orders"; pg -c "$L"
echo "CREATE INDEX idx_shop_updated ON orders (shop_id, updated_at)" | my
echo "### G. Chi phi cua ', id DESC' khi da co index (shop_id, updated_at)"
m() { echo "EXPLAIN ANALYZE SELECT * FROM orders WHERE shop_id = 7 ORDER BY $1 LIMIT 20" | my -r; }
p() { pg -c "EXPLAIN (ANALYZE, BUFFERS, COSTS OFF) SELECT * FROM orders WHERE shop_id = 7 ORDER BY $1 LIMIT 20"; }
for o in "updated_at DESC" "updated_at DESC, id DESC" "updated_at DESC, id ASC"; do echo "--- MySQL $o"; for i in 1 2 3; do m "$o" >/tmp/o; done; cat /tmp/o; done
for o in "updated_at DESC" "updated_at DESC, id DESC"; do echo "--- PostgreSQL $o"; for i in 1 2 3; do p "$o" >/tmp/o; done; cat /tmp/o; done
pg -c "CREATE INDEX idx_shop_updated_id ON orders (shop_id, updated_at, id)" -c "VACUUM ANALYZE orders"
echo "--- PostgreSQL updated_at DESC, id DESC, index (shop_id, updated_at, id)"; for i in 1 2 3; do p "updated_at DESC, id DESC" >/tmp/o; done; cat /tmp/o
echo "### H. Don moi chen vao giua trang 1 va trang 2, ORDER BY da co id"
(echo "SELECT id FROM orders WHERE shop_id = 7 ORDER BY created_at DESC, id DESC LIMIT 20;"
 echo "INSERT INTO orders (shop_id, status, total, created_at, updated_at) VALUES (7,'DONE',1,'2026-02-01','2026-02-01'),(7,'DONE',1,'2026-02-01','2026-02-01'),(7,'DONE',1,'2026-02-01','2026-02-01');"
 echo "SELECT id FROM orders WHERE shop_id = 7 ORDER BY created_at DESC, id DESC LIMIT 20 OFFSET 20;") | my | tally 20
