#!/usr/bin/env bash
# Doi chieu hanh vi cua MySQL 8.0.41 cho cac cau so sanh trong bai.
cd "$(dirname "$0")"
mkdir -p results
docker compose --profile mysql up -d --wait mysql >/dev/null 2>&1
my() { docker compose exec -T -e MYSQL_PWD=demo mysql mysql -uroot -t demo "$@" 2>&1; }
hold() { my -N <<< "$1 SELECT SLEEP(${2:-4}); ROLLBACK;" >/dev/null & sleep 1.5; }
{
my < mysql-schema.sql
echo "== M1. Gia tri mac dinh"
my -e "SELECT VERSION() AS ban, @@transaction_isolation AS isolation_mac_dinh, @@innodb_lock_wait_timeout AS lock_wait_timeout_giay"
echo "== M2. REPEATABLE READ, UPDATE theo cot khong index (khop dung 1 dong): so dong bi khoa"
hold "BEGIN; UPDATE invoices SET status = 'paid' WHERE amount = 200;"
my -e "SELECT INDEX_NAME, LOCK_MODE, LOCK_DATA FROM performance_schema.data_locks WHERE OBJECT_NAME = 'invoices' AND LOCK_TYPE = 'RECORD'"
my -e "SET innodb_lock_wait_timeout = 1; UPDATE invoices SET amount = amount + 1 WHERE id = 3"
wait
echo "== M3. REPEATABLE READ, UPDATE shop 20 chan shop 15 them hoa don (gap lock)"
hold "BEGIN; UPDATE invoices SET status = 'paid' WHERE shop_id = 20;"
my -e "SET innodb_lock_wait_timeout = 1; INSERT INTO invoices (shop_id, code) VALUES (15, 'HD-15')"
wait
echo "== M4. Loi trung key co huy ca transaction khong"
my -f <<'SQL'
BEGIN;
UPDATE invoices SET amount = 999 WHERE id = 1;
INSERT INTO invoices (shop_id, code) VALUES (20, 'HD-01');
UPDATE invoices SET amount = 888 WHERE id = 3;
COMMIT;
SELECT id, amount FROM invoices ORDER BY id;
UPDATE invoices SET amount = id * 100;
SQL
echo "== M5. REPEATABLE READ, UPDATE dong vua bi transaction khac sua va commit"
( my <<< "BEGIN; SELECT id, status, amount AS amount_luc_dau FROM invoices WHERE id = 2; SELECT SLEEP(3); UPDATE invoices SET status = 'paid' WHERE id = 2 AND status = 'draft'; SELECT ROW_COUNT() AS so_dong_bi_sua; SELECT id, status, amount AS amount_sau_update FROM invoices WHERE id = 2; ROLLBACK;" | grep -v SLEEP ) &
sleep 1.5; my -e "UPDATE invoices SET amount = amount + 50 WHERE id = 2"; wait
my -e "UPDATE invoices SET amount = 200 WHERE id = 2"
echo "== M6. SERIALIZABLE, SELECT thuong co lay khoa khong"
hold "SET TRANSACTION ISOLATION LEVEL SERIALIZABLE; BEGIN; SELECT * FROM invoices WHERE id = 2;"
my -e "SELECT INDEX_NAME, LOCK_MODE, LOCK_DATA FROM performance_schema.data_locks WHERE OBJECT_NAME = 'invoices' AND LOCK_TYPE = 'RECORD'"
my -e "SET innodb_lock_wait_timeout = 1; UPDATE invoices SET amount = 1 WHERE id = 2"
wait
echo "== M7. Cau UPDATE stock theo shop_id: 8 client x 250 cau, 4 shop"
my <<'SQL'
SET SESSION cte_max_recursion_depth = 20000;
CREATE TABLE stock (id INT PRIMARY KEY, shop_id INT NOT NULL, qty INT NOT NULL, KEY idx_stock_shop (shop_id));
INSERT INTO stock WITH RECURSIVE s(n) AS (SELECT 1 UNION ALL SELECT n + 1 FROM s WHERE n < 10000) SELECT n, 1 + (n - 1) % 200, 0 FROM s;
ANALYZE TABLE stock;
EXPLAIN UPDATE stock SET qty = qty + 1 WHERE shop_id = 2;
SQL
for iso in "REPEATABLE READ" "READ COMMITTED"; do for run in 1 2 3; do
  my -e "UPDATE stock SET qty = 0"
  docker compose exec -T -e MYSQL_PWD=demo mysql bash -c "for c in 1 2 3 4 5 6 7 8; do ( { echo 'SET SESSION TRANSACTION ISOLATION LEVEL $iso;'; for i in \$(seq 1 250); do echo \"UPDATE stock SET qty = qty + 1 WHERE shop_id = \$((RANDOM % 4 + 1));\"; done; } | mysql -f -uroot demo 2>&1 | grep -c 'ERROR 1213' ) & done; wait" | paste -sd' ' | awk -v l="$iso, lan $run" '{s=0; for(i=1;i<=NF;i++) s+=$i; print l ": deadlock " s "/2000"}'
  my -N -e "SELECT CONCAT('   kiem tra: so cau thanh cong = ', CAST(SUM(qty) / 50 AS SIGNED)) FROM stock" | grep -o 'kiem tra.*[0-9]'
done; done
} 2>&1 | tee results/mysql-compare.txt
docker compose --profile mysql rm -sf mysql >/dev/null 2>&1
