#!/usr/bin/env bash
# PostgreSQL 18: buffer khi doc 1 document theo id, WAL va byte ghi file du lieu khi sua 1 truong nho.
cd "$(dirname "$0")"; export MSYS_NO_PATHCONV=1; C=loc-pg
docker rm -f $C >/dev/null 2>&1
docker run -d --name $C --memory 300m -e POSTGRES_PASSWORD=lab postgres:18 -c shared_buffers=96MB \
  -c synchronous_commit=off -c autovacuum=off -c jit=off -c max_wal_size=4GB -c checkpoint_timeout=1h >/dev/null
docker cp data $C:/lab >/dev/null
until docker exec $C psql -h 127.0.0.1 -U postgres -c 'select 1' >/dev/null 2>&1; do sleep 0.5; done
docker exec -i $C psql -U postgres -X -q -v ON_ERROR_STOP=1 <<'SQL'
select version();
create table kq(stt serial, doc_size text, thao_tac text, wal_moi_update bigint, file_moi_update bigint);
create procedure run(tbl text, label text, expr text, one_doc bool default false) language plpgsql as $$
declare l pg_lsn; w bigint; b bigint; n int := 200; i int;
begin
  -- luot lam nong sau checkpoint de full-page image khong lam lech so do
  checkpoint; commit;
  for i in 1..n loop execute format('update %I set %s where id=%s', tbl, replace(expr,'$P','1'), case when one_doc then 1 else i end); commit; end loop;
  select buffers_written into b from pg_stat_checkpointer;
  l := pg_current_wal_insert_lsn();
  for i in 1..n loop execute format('update %I set %s where id=%s', tbl, replace(expr,'$P',(2+case when one_doc then i else 0 end)::text), case when one_doc then 1 else i end); commit; end loop;
  w := (pg_current_wal_insert_lsn() - l)/n;
  insert into kq(doc_size,thao_tac,wal_moi_update) values (tbl,label,w); commit;
end $$;
create table p4(id bigint primary key, views_col int default 1000, doc jsonb);
create table p10(like p4 including all); create table p100(like p4 including all);
\copy p4(id,doc) from '/lab/p4.tsv'
\copy p10(id,doc) from '/lab/p10.tsv'
\copy p100(id,doc) from '/lab/p100.tsv'
vacuum analyze;
\echo '== Kich thuoc nhi phan trung binh va kich thuoc sau nen/luu'
select 'p4' t, avg(pg_column_size(doc))::int luu, avg(octet_length(doc::text))::int van_ban from p4
union all select 'p10', avg(pg_column_size(doc))::int, avg(octet_length(doc::text))::int from p10
union all select 'p100', avg(pg_column_size(doc))::int, avg(octet_length(doc::text))::int from p100;
\echo '== Doc 1 document theo id (buffer 8 KB)'
\t on
select 'p4'; explain (analyze,buffers,serialize,costs off,timing off,summary off) select doc from p4 where id=500;
select 'p10'; explain (analyze,buffers,serialize,costs off,timing off,summary off) select doc from p10 where id=500;
select 'p100'; explain (analyze,buffers,serialize,costs off,timing off,summary off) select doc from p100 where id=500;
\t off
call run('p4','sua views trong JSON',$e$doc=jsonb_set(doc,'{views}',to_jsonb(1000+$P))$e$);
call run('p10','sua views trong JSON',$e$doc=jsonb_set(doc,'{views}',to_jsonb(1000+$P))$e$);
call run('p100','sua views trong JSON',$e$doc=jsonb_set(doc,'{views}',to_jsonb(1000+$P))$e$);
call run('p4','status dai hon',$e$doc=jsonb_set(doc,'{status}',to_jsonb('PROCESSING_'||$P))$e$);
call run('p10','status dai hon',$e$doc=jsonb_set(doc,'{status}',to_jsonb('PROCESSING_'||$P))$e$);
call run('p100','status dai hon',$e$doc=jsonb_set(doc,'{status}',to_jsonb('PROCESSING_'||$P))$e$);
call run('p10','views la cot thuong','views_col=1000+$P');
call run('p100','views la cot thuong','views_col=1000+$P');
\echo '== WAL moi lan UPDATE (byte), da qua luot lam nong'
select doc_size,thao_tac,wal_moi_update from kq order by stt;
SQL
echo "== 200 lan sua views tren CUNG mot document ~10 KB: byte ghi file du lieu sau checkpoint"
docker exec -i $C psql -U postgres -X -q -t <<'SQL'
checkpoint;
select pg_stat_reset_shared('checkpointer') \g /dev/null
select pg_current_wal_insert_lsn() as l0 \gset
do $$ begin for i in 1..200 loop update p10 set doc=jsonb_set(doc,'{views}',to_jsonb(3000+i)) where id=700; commit; end loop; end $$;
select 'WAL tong', pg_current_wal_insert_lsn() - :'l0'::pg_lsn;
checkpoint;
select 'file du lieu (buffer 8KB)', buffers_written, buffers_written*8192 from pg_stat_checkpointer;
SQL
docker rm -f $C >/dev/null
