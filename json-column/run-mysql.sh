#!/usr/bin/env bash
# Moi phep do "cache lanh" khoi dong lai mysqld roi dem Innodb_pages_read (page 16 KB doc tu dia).
cd "$(dirname "$0")"; OUT=results/mysql.txt
q(){ docker compose exec -T -e MYSQL_PWD=lab mysql mysql --default-character-set=utf8mb4 -h127.0.0.1 -uroot lab "$@" 2>&1; }
cold(){ docker compose restart -t 20 mysql >/dev/null 2>&1; docker compose up -d --wait mysql >/dev/null 2>&1; }
val="select variable_value from performance_schema.global_status where variable_name="
if [ "$1" != "-m" ]; then
  docker compose up -d --wait mysql
  q < mysql/load-eav.sql & q < mysql/load-size.sql & q < mysql/load-phone.sql & wait
fi
pages(){ # $1 nhan, $2 so lan chia, $3 cac cau query
  echo "set @a=($val'Innodb_pages_read'); $3 select '$1' cau, (($val'Innodb_pages_read')-@a)/$2 page_tu_dia;" | q -N | tail -1; }
{
echo "=== 1. Doc mot san pham, cache lanh, trung binh 10 san pham cach xa nhau"
cold; W=""; for t in av ai ad av2 ai2 ad2 product_doc; do W="$W select count(*) into @x from $t where product_id=1;"; done; echo "$W" | q
IDS="1937 3937 5937 7937 9937 11937 13937 15937 17937 19937"
e(){ for i in $IDS; do for t in $1; do echo "select count(value) into @x from $t where product_id=$i;"; done; done; }
pages 'EAV, ghi mot lan' 10 "$(e 'av ai ad')"; pages 'EAV, bo sung dan' 10 "$(e 'av2 ai2 ad2')"
pages 'Mot cot JSON' 10 "$(for i in $IDS; do echo "select length(doc) into @x from product_doc where product_id=$i;"; done)"
echo "=== 2. SUM(price) theo shop_id khong co index, cache lanh"
for t in p_core p03 p35 p10; do pages "$t" 1 "select sum(price) into @x from $t where shop_id=7;"; done
cold; echo "-- SELECT * khong dong nao khop, cache lanh"
for t in p03 p35 p10; do pages "$t" 1 "select * from $t where shop_id=999;"; done
echo "=== 3. Dung luong"; echo "set session information_schema_stats_expiry=0; select table_name, round(data_length/1024) data_kb, data_length div 100000 byte_moi_dong_neu_100k from information_schema.tables where table_schema='lab' and table_name in ('p_core','p03','p35','p10','short_col','short_json','av','ai','ad','av2','ai2','ad2','product_doc') order by 1;" | q -t
echo "=== 4. Moi ->> co doc lai LOB khong (doc logic, 10.000 document ~10 KB)"
for f in "'1 truong'|length(attributes->>'\$.brand')" "'3 truong'|length(attributes->>'\$.brand')+length(attributes->>'\$.ram')+length(attributes->>'\$.views')"; do
 echo "set @a=($val'Innodb_buffer_pool_read_requests'); select sum(${f#*|}) into @x from p10; select ${f%|*}, ($val'Innodb_buffer_pool_read_requests')-@a doc_logic;" | q -N | tail -1; done
q -t --force < mysql/search.sql; q -t < mysql/modify.sql
} | tee $OUT
