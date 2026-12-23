\set ON_ERROR_STOP 1
set client_min_messages=warning;
\echo '=== 5. Planner doan so dong: 200.000 san pham'
create or replace function est(q text) returns table(uoc_luong bigint, thuc_te bigint, node text) language plpgsql as $$
declare r json; begin execute 'explain (analyze,format json,timing off) '||q into r;
 return query select (r->0->'Plan'->>'Plan Rows')::numeric::bigint,(r->0->'Plan'->>'Actual Rows')::numeric::bigint,r->0->'Plan'->>'Node Type'; end $$;
drop table if exists phone, stock;
create table phone(id bigint primary key, brand text, attributes jsonb);
insert into phone select i, b, jsonb_build_object('sku','SKU-'||i,'brand',b,'ram',(array[2,3,4,4,4,6,6,6,8,12])[(hashint4(i*3)&1023)%10+1],'is_5g',(hashint4(i*5)&1)=1,'dual_sim',(hashint4(i*7)&1)=1,'color',(array['Den','Trang','Xanh'])[i%3+1],'specs',jsonb_build_array(left(md5(i::text),8),left(md5((i+1)::text),8))) from (select i,case when (hashint4(i)&1)=1 then 'Samsung' else (array['Apple','Xiaomi','Oppo'])[i%3+1] end b from generate_series(1,200000) i) x;
create table stock(product_id bigint primary key, qty int); insert into stock select i,i%100 from generate_series(1,200000) i;
vacuum analyze;
select 'cot brand = Samsung' dieu_kien, * from est($$select id from phone where brand='Samsung'$$)
union all select 'JSON brand = Samsung', * from est($$select id from phone where attributes->>'brand'='Samsung'$$)
union all select 'JSON sku = SKU-777', * from est($$select id from phone where attributes->>'sku'='SKU-777'$$)
union all select 'JSON ram >= 8', * from est($$select id from phone where (attributes->>'ram')::int>=8$$)
union all select 'JSON key go sai IS NULL', * from est($$select id from phone where attributes->>'barnd' is null$$)
union all select 'JSON @> brand Samsung', * from est($$select id from phone where attributes @> '{"brand":"Samsung"}'$$);
\set j '$$select p.id,s.qty from phone p join stock s on s.product_id=p.id where p.attributes->>''brand''=''Samsung'' and p.attributes->>''is_5g''=''true'' and p.attributes->>''dual_sim''=''true''$$'
select 'JOIN 3 dieu kien JSON' cau, *, buf(:j) buffer from est(:j);
create statistics st_phone on (attributes->>'brand'),(attributes->>'is_5g'),(attributes->>'dual_sim') from phone; analyze phone;
select 'sau CREATE STATISTICS + ANALYZE' cau, *, buf(:j) buffer from est(:j);
\echo '=== 6. Index: kich thuoc va cau WHERE nao dung duoc'
create index i_col on phone(brand); create index i_expr on phone((attributes->>'sku')); create index i_gin on phone using gin(attributes);
analyze phone;
select 'bang phone' t, pg_size_pretty(pg_relation_size('phone')) union all select 'B-tree (attributes->>sku)',pg_size_pretty(pg_relation_size('i_expr')) union all select 'GIN jsonb_ops ca document',pg_size_pretty(pg_relation_size('i_gin'));
drop index i_expr; 
\echo '-- ->> khi chi co GIN:'
explain (costs off) select id from phone where attributes->>'sku'='SKU-777';
\echo '-- @> khi co GIN:'
explain (costs off) select id from phone where attributes @> '{"sku":"SKU-777"}';
\echo '-- khoang gia tri khi chi co GIN:'
explain (costs off) select id from phone where (attributes->>'ram')::int >= 8;
drop index i_gin; create index i_path on phone using gin(attributes jsonb_path_ops);
select 'GIN jsonb_path_ops' t, pg_size_pretty(pg_relation_size('i_path'));
create index i_expr on phone((attributes->>'sku')); analyze phone;
\echo '-- ->> khi co expression index:'
explain (costs off) select id from phone where attributes->>'sku'='SKU-777';
