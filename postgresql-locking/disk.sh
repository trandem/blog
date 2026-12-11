#!/usr/bin/env bash
# Chung minh khoa dong nam trong file du lieu: doc thang byte tren disk truoc va sau CHECKPOINT.
cd "$(dirname "$0")"
mkdir -p results
psql() { docker compose exec -T postgres psql -X -U demo -d demo "$@"; }
q() { psql -At -c "$1"; }
{
psql -q < schema.sql
psql -q -c "CREATE EXTENSION IF NOT EXISTS pg_walinspect"
q "SELECT count(*) FROM invoices" >/dev/null
psql -q -c "CHECKPOINT"
FILE=$(q "SELECT pg_relation_filepath('invoices')")
OFF=$(q "SELECT lp_off FROM heap_page_items(get_raw_page('invoices', 0)) WHERE lp = 2")
echo "File cua bang invoices   : $FILE"
echo "Dong id = 2 bat dau o byte: $OFF (4 byte dau la xmin, 4 byte sau la xmax)"
disk() { docker compose exec -T postgres sh -c "od -A d -t u4 -j $OFF -N 8 \$PGDATA/$FILE" | head -1 | awk '{print "xmin = " $2 ", xmax = " $3}'; }
ram()  { q "SELECT 'xmin = ' || t_xmin || ', xmax = ' || t_xmax FROM heap_page_items(get_raw_page('invoices', 0)) WHERE lp = 2"; }
echo; echo "== Buoc 1. Chua ai khoa"
echo "tren disk: $(disk)"; echo "tren RAM : $(ram)"
L0=$(q "SELECT pg_current_wal_insert_lsn()")
( { echo "BEGIN; SELECT id FROM invoices WHERE id = 2 FOR UPDATE; SELECT 'transaction ID cua A = ' || pg_current_xact_id();"; sleep 14; echo "ROLLBACK;"; } | psql -q -At | sed 's/^/[A] /' ) &
sleep 3
XID=$(q "SELECT xmax FROM invoices WHERE id = 2")
echo; echo "== Buoc 2. Session A chay SELECT ... FOR UPDATE tren id = 2, KHONG sua du lieu, chua commit"
echo "tren RAM : $(ram)"
echo "tren disk: $(disk)     <- chua ghi xuong"
echo; echo "== Buoc 3. WAL da co ban ghi khoa"
q "SELECT pg_logical_emit_message(true, 'x', 'x')" >/dev/null   # mot commit nho de day WAL xuong disk, pg_walinspect chi doc phan da ghi
L1=$(q "SELECT pg_current_wal_flush_lsn()")
psql -c "SELECT xid, resource_manager AS rm, record_type, record_length AS len, description FROM pg_get_wal_records_info('$L0', '$L1') WHERE record_type LIKE '%LOCK%' AND resource_manager = 'Heap'"
psql -q -c "CHECKPOINT"
echo "== Buoc 4. Sau CHECKPOINT (PostgreSQL ghi page tu RAM xuong disk), A van chua commit"
echo "tren RAM : $(ram)"
echo "tren disk: $(disk)"
echo; echo "== Buoc 5. Trang thai transaction $XID (doc tu pg_xact) khi A con mo"
q "SELECT 'pg_xact_status = ' || pg_xact_status('$XID')"
wait
echo; echo "== Buoc 6. A da ROLLBACK"
echo "tren RAM : $(ram)"
q "SELECT 'pg_xact_status = ' || pg_xact_status('$XID')"
echo "xin khoa NOWAIT: id = $(q "SELECT id FROM invoices WHERE id = 2 FOR UPDATE NOWAIT") (khoa duoc ngay)"
} 2>&1 | tee results/disk.txt
