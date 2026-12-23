\echo '=== 1. Doc san pham: EAV (3 bang gia tri) so voi mot cot jsonb. 20.000 san pham, 30 thuoc tinh'
\set ON_ERROR_STOP 1
set client_min_messages=warning;
create or replace function buf(q text) returns bigint language plpgsql as $$
declare r json; begin
  execute 'explain (analyze,buffers,serialize,format json,timing off) '||q into r;
  execute 'explain (analyze,buffers,serialize,format json,timing off) '||q into r;  -- luot 2: bo phan doc catalog
  return (r->0->'Plan'->>'Shared Hit Blocks')::bigint+(r->0->'Plan'->>'Shared Read Blocks')::bigint
    +coalesce((r->0->'Serialization'->>'Shared Hit Blocks')::bigint+(r->0->'Serialization'->>'Shared Read Blocks')::bigint,0);
end $$;
drop table if exists av,ai,ad,av2,ai2,ad2,product_doc;
create table av(product_id bigint, attribute_id int, value text, primary key(product_id,attribute_id));
create table ai(product_id bigint, attribute_id int, value int, primary key(product_id,attribute_id));
create table ad(product_id bigint, attribute_id int, value numeric(12,2), primary key(product_id,attribute_id));
create table av2(like av including all); create table ai2(like ai including all); create table ad2(like ad including all);
-- a) moi san pham ghi du thuoc tinh trong mot lan
insert into av select p,a,'Gia tri '||left(md5(p||'-'||a),12) from generate_series(1,20000) p, generate_series(1,18) a order by p,a;
insert into ai select p,a,(p*a)%1000 from generate_series(1,20000) p, generate_series(19,26) a order by p,a;
insert into ad select p,a,(p*a)%100000/100.0 from generate_series(1,20000) p, generate_series(27,30) a order by p,a;
-- b) thuoc tinh duoc bo sung dan: moi dot them mot thuoc tinh cho ca danh muc
insert into av2 select * from av order by attribute_id,product_id; insert into ai2 select * from ai order by attribute_id,product_id; insert into ad2 select * from ad order by attribute_id,product_id;
create table product_doc(product_id bigint primary key, doc jsonb);
insert into product_doc select p,(select jsonb_object_agg('attr_'||a,v) from (select attribute_id a,to_jsonb(value) v from av where product_id=p union all select attribute_id,to_jsonb(value) from ai where product_id=p union all select attribute_id,to_jsonb(value) from ad where product_id=p) x) from generate_series(1,20000) p;
vacuum analyze;
select round(avg(octet_length(doc::text))) doc_van_ban, round(avg(pg_column_size(doc))) doc_luu from product_doc;
select 'EAV, ghi mot lan' cach, sum(case when n=1 then b end) "1 san pham (buffer)", sum(case when n=20 then b end) "20 san pham (buffer)" from (
  select 1 n, buf('select * from '||t||' where product_id=12345') b from unnest(array['av','ai','ad']) t
  union all select 20, buf('select * from '||t||' where product_id in (select (i*937)%20000+1 from generate_series(1,20) i)') from unnest(array['av','ai','ad']) t) x
union all select 'EAV, bo sung dan', sum(case when n=1 then b end), sum(case when n=20 then b end) from (
  select 1 n, buf('select * from '||t||' where product_id=12345') b from unnest(array['av2','ai2','ad2']) t
  union all select 20, buf('select * from '||t||' where product_id in (select (i*937)%20000+1 from generate_series(1,20) i)') from unnest(array['av2','ai2','ad2']) t) x
union all select 'Mot cot jsonb', buf('select doc from product_doc where product_id=12345'), buf('select doc from product_doc where product_id in (select (i*937)%20000+1 from generate_series(1,20) i)');
select 'EAV 3 bang' cach, pg_size_pretty(sum(pg_total_relation_size(t::regclass))) from unnest(array['av','ai','ad']) t union all select 'jsonb', pg_size_pretty(pg_total_relation_size('product_doc'));
