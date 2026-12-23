#!/usr/bin/env bash
# MySQL 8.0.41: page doc tu dia khi doc 1 document theo id (cache lanh), redo + binlog khi sua 1 truong nho.
cd "$(dirname "$0")"; export MSYS_NO_PATHCONV=1; C=loc-my
docker rm -f $C >/dev/null 2>&1
docker run -d --name $C --memory 600m -e MYSQL_ROOT_PASSWORD=lab mysql:8.0.41 --innodb-flush-log-at-trx-commit=2 --sync-binlog=0 \
  --innodb-buffer-pool-dump-at-shutdown=OFF --innodb-buffer-pool-load-at-startup=OFF --secure-file-priv= --innodb-buffer-pool-size=192M >/dev/null
docker cp data $C:/lab >/dev/null
q(){ docker exec -i -e MYSQL_PWD=lab $C mysql -h127.0.0.1 -uroot --local-infile=0 "$@"; }
wait_up(){ until echo 'select 1' | q >/dev/null 2>&1; do sleep 0.5; done; }
wait_up
q -t <<'SQL'
select version();
create database lab; use lab;
create table p4(id bigint primary key, views_col int default 1000, doc json);
create table p10 like p4; create table p100 like p4;
load data infile '/lab/p4.tsv' into table p4 fields terminated by '\t' escaped by '' (id,doc);
load data infile '/lab/p10.tsv' into table p10 fields terminated by '\t' escaped by '' (id,doc);
load data infile '/lab/p100.tsv' into table p100 fields terminated by '\t' escaped by '' (id,doc);
create table kq(stt int auto_increment primary key, doc_size varchar(10), thao_tac varchar(60), redo_moi_update bigint, binlog_moi_update bigint);
delimiter //
create procedure run(tbl varchar(10), label varchar(60), expr varchar(300), one_doc bool)
begin
  declare i int default 1; declare l0,b0,l1,b1 bigint;
  set @s=concat('update ',tbl,' set ',expr,' where id=?'); prepare st from @s;
  do sleep(1);
  select storage_engines->>'$.InnoDB.LSN', `local`->>'$.binary_log_position' into l0,b0 from performance_schema.log_status;
  while i<=200 do set @i=if(one_doc,700,i); set @v=2000+i+if(one_doc,1000,0); execute st using @i; set i=i+1; end while;
  do sleep(1);
  select storage_engines->>'$.InnoDB.LSN', `local`->>'$.binary_log_position' into l1,b1 from performance_schema.log_status;
  insert into kq(doc_size,thao_tac,redo_moi_update,binlog_moi_update) values(tbl,label,(l1-l0)/200,(b1-b0)/200);
end//
delimiter ;
select 'p4' t, round(avg(json_storage_size(doc))) nhi_phan from p4 union all select 'p10', round(avg(json_storage_size(doc))) from p10 union all select 'p100', round(avg(json_storage_size(doc))) from p100;
set @inc="doc=json_set(doc,'$.views',@v)";
set @full="doc=cast(cast(json_set(doc,'$.views',@v+1) as char) as json)";
call run('p4','JSON_SET views, binlog mac dinh',@inc,0); call run('p10','JSON_SET views, binlog mac dinh',@inc,0); call run('p100','JSON_SET views, binlog mac dinh',@inc,0);
call run('p10','ORM ghi ca document (SET doc=...)',@full,0); call run('p100','ORM ghi ca document (SET doc=...)',@full,0);
call run('p10','JSON_SET status dai hon',"doc=json_set(doc,'$.status','PROCESSING')",0); call run('p100','JSON_SET status dai hon',"doc=json_set(doc,'$.status','PROCESSING')",0);
call run('p10','views la cot thuong','views_col=@v',0); call run('p100','views la cot thuong','views_col=@v',0);
set session binlog_row_value_options='PARTIAL_JSON', session binlog_row_image='MINIMAL';
set @inc="doc=json_set(doc,'$.views',@v+5)";
call run('p4','JSON_SET views, PARTIAL_JSON + MINIMAL',@inc,0); call run('p10','JSON_SET views, PARTIAL_JSON + MINIMAL',@inc,0); call run('p100','JSON_SET views, PARTIAL_JSON + MINIMAL',@inc,0);
select doc_size,thao_tac,redo_moi_update,binlog_moi_update from kq order by stt;
SQL
echo "== Doc 1 document theo id, cache lanh: trung binh 10 id cach xa nhau (page 16 KB tu dia)"
for t in p4 p10 p100; do
  docker restart -t 20 $C >/dev/null; wait_up
  { echo "use lab; select length(cast(doc as char)) from $t where id=1; do sleep(0.5);"
    echo "select variable_value into @a from performance_schema.global_status where variable_name='Innodb_pages_read';"
    for i in 95 195 295 395 495 595 695 795 895 995; do echo "select length(cast(doc as char)) into @x from $t where id=$i;"; done
    echo "select '$t' t, (variable_value-@a)/10 page_moi_document from performance_schema.global_status where variable_name='Innodb_pages_read';"; } | q -N | tail -1
done
docker rm -f $C >/dev/null
