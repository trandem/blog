\set ON_ERROR_STOP 1
set client_min_messages=warning;
\echo '=== 7. HOT update khi sua views trong JSON, 1.000 san pham (document ~0,1 KB, fillfactor 50)'
drop table if exists h1,h2,h3,hist_json,hist_row;
create table h1(id int primary key, attributes jsonb) with (fillfactor=50);
create table h2(like h1 including all) with (fillfactor=50); create table h3(like h1 including all) with (fillfactor=50);
insert into h1 select i,jsonb_build_object('brand','Samsung','views',1000,'note',md5(i::text)||md5((i+1)::text)) from generate_series(1,1000) i;
insert into h2 select * from h1; insert into h3 select * from h1;
create index on h2((attributes->>'brand'));
alter table h3 add column brand text generated always as (attributes->>'brand') stored; create index on h3(brand);
vacuum analyze; select pg_stat_reset() \g /dev/null
update h1 set attributes=jsonb_set(attributes,'{views}','1001'); update h2 set attributes=jsonb_set(attributes,'{views}','1001'); update h3 set attributes=jsonb_set(attributes,'{views}','1001');
select pg_stat_force_next_flush(); select pg_sleep(0.5) \g /dev/null
select relname, case relname when 'h1' then 'khong index tren JSON' when 'h2' then 'expression index (attributes->>brand)' else 'cot STORED brand + index' end cach, n_tup_upd, n_tup_hot_upd from pg_stat_user_tables where relname in ('h1','h2','h3') order by 1;
\echo '=== 8. Mang lon dan: noi 2.000 lan doi gia vao mang trong JSON so voi bang con'
create table hist_json(id int primary key, attributes jsonb); insert into hist_json values (1,'{"price_history":[]}');
create table hist_row(id bigserial primary key, product_id int, at timestamptz, price int, by_user text); create index on hist_row(product_id,at);
create procedure append_test() language plpgsql as $$ declare l pg_lsn; a bigint; b bigint; begin
 l:=pg_current_wal_insert_lsn(); for i in 1..2000 loop update hist_json set attributes=jsonb_set(attributes,'{price_history}',(attributes->'price_history')||jsonb_build_object('at','2026-12-24T10:00:00Z','price',100000+i,'by','user_'||left(md5(i::text),8))) where id=1; commit; end loop; a:=pg_current_wal_insert_lsn()-l;
 l:=pg_current_wal_insert_lsn(); for i in 1..2000 loop insert into hist_row(product_id,at,price,by_user) values(1,now(),100000+i,'user_'||left(md5(i::text),8)); commit; end loop; b:=pg_current_wal_insert_lsn()-l;
 raise warning 'WAL mang trong JSON: %, bang con: %', pg_size_pretty(a), pg_size_pretty(b); end $$;
set client_min_messages=warning; call append_test(); drop procedure append_test;
select octet_length(attributes::text) document_cuoi_byte from hist_json;
\echo '=== 9. Cac bay khong bao loi'
drop table if exists t9; create table t9(id int primary key, attributes jsonb, constraint c check ((attributes->>'price')::numeric > 0));
insert into t9 values (1,'{"price":100,"status":"ACTIVE"}'),(2,'{"pirce":-50}');
select 'CHECK de lot key go sai' bay, count(*) from t9 where id=2 union all select '<> ACTIVE bo sot dong thieu key', count(*) from t9 where attributes->>'status' <> 'ACTIVE' union all select 'IS DISTINCT FROM', count(*) from t9 where attributes->>'status' is distinct from 'ACTIVE' union all select '@> {} khop moi dong', count(*) from t9 where attributes @> '{}';
update t9 set attributes=jsonb_set(attributes,'{status}',to_jsonb(null::text)) where id=1; select 'jsonb_set voi tham so NULL' bay, attributes is null ca_cot_thanh_null from t9 where id=1;
