#!/usr/bin/env bash
# Cach chay: xem README.md. Ket qua ghi vao results/.
cd "$(dirname "$0")"; source lib.sh
ROWS=${ROWS:-1000000}; TIES=${TIES:-50}
load() { (echo "SET @rows=$ROWS, @ties=$TIES;"; cat schema-mysql.sql) | my >/dev/null; pg -q -v rows=$ROWS -v ties=$TIES < schema-pg.sql 2>/dev/null; }
# ca <ten> <so trang> <size> <menh de>
ca() {
  echo "### $1"; echo "    $4 | $2 trang x $3"
  echo "    MySQL:      $(raw $2 $3 "$4" | my | tally $3)"
  echo "EXPLAIN FORMAT=TREE SELECT * FROM orders $4 LIMIT $3 OFFSET $3" | my -r | sed 's/^/        /;/^ *$/d'
  echo "    PostgreSQL: $(raw $2 $3 "$4" | pg | tally $3)"
  pg -c "EXPLAIN (COSTS OFF) SELECT * FROM orders $4 LIMIT $3 OFFSET $3" | sed 's/^/        /'
}
load
echo "MySQL $(echo 'SELECT VERSION()' | my), PostgreSQL $(pg -c 'SHOW server_version'), rows=$ROWS ties=$TIES"
ca "1. Mot shop"                         50 20 "WHERE shop_id = 7 ORDER BY created_at DESC"
ca "2. API nhan nhieu shop"              50 20 "WHERE shop_id IN (7, 8, 9) ORDER BY created_at DESC"
ca "3. Nhieu shop, them id"              50 20 "WHERE shop_id IN (7, 8, 9) ORDER BY created_at DESC, id DESC"
ca "4. Doi cot sort sang status"         50 20 "WHERE shop_id = 7 ORDER BY status"
ca "5. Doi cot sort sang updated_at"    50 20 "WHERE shop_id = 7 ORDER BY updated_at DESC"
