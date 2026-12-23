\set ON_ERROR_STOP 1
set client_min_messages=warning;
\echo '=== 2. Cot JSON lam bang chinh to ra: 10.000 san pham'
drop table if exists p03,p35,p10,p_core,short_col,short_json;
create table p_core(id bigint primary key, shop_id int, category_id int, status text, price numeric(12,2), created_at timestamptz);
insert into p_core select i,i%50,i%200,(array['ACTIVE','DRAFT'])[i%2+1],(i*7919)%1000000/100.0,'2026-01-01'::timestamptz+i*interval '1 min' from generate_series(1,10000) i;
do $$ declare s record; begin for s in select * from (values ('p03',2),('p35',47),('p10',143)) v(t,n) loop
 execute format('create table %I(like p_core including all, attributes jsonb)',s.t);
 execute format($q$insert into %I select c.*, jsonb_build_object('brand',(array['Samsung','Apple','Xiaomi','Oppo'])[c.id%%4+1],'ram',(array[4,6,8,12])[c.id%%4+1],'views',1000,'specs',(select jsonb_agg(jsonb_build_object('code','attr_'||j,'label','Thuoc tinh '||j,'value','Gia tri '||left(md5(c.id||'-'||j),8))) from generate_series(1,%s) j)) from p_core c$q$,s.t,s.n);
end loop; end $$;
vacuum analyze;
select t bang, pg_size_pretty(pg_relation_size(t::regclass)) bang_chinh, pg_size_pretty(pg_table_size(t::regclass)) ca_toast, buf('select sum(price) from '||t||' where shop_id=7') sum_price_buffer, buf('select * from '||t||' where shop_id=999') select_sao_0_dong, buf('select * from '||t||' where shop_id=7 limit 20') select_sao_20_dong from unnest(array['p_core','p03','p35','p10']) t;
select t, round(avg(octet_length(a::text))) van_ban, round(avg(pg_column_size(a))) luu from (select 'p03' t,attributes a from p03 union all select 'p35',attributes from p35 union all select 'p10',attributes from p10) x group by 1 order by 2;
\echo '=== 3. Ten key lap lai o tung dong: 100.000 san pham, 8 thuoc tinh ngan'
create table short_col(id bigint primary key, brand text, color text, ram int, storage int, battery int, weight int, origin text, warranty int);
insert into short_col select i,(array['Samsung','Apple','Xiaomi','Oppo'])[i%4+1],(array['Den','Trang','Xanh'])[i%3+1],4+i%4*4,64*(1+i%4),4000+i%1000,150+i%100,(array['VN','CN','KR'])[i%3+1],12 from generate_series(1,100000) i;
create table short_json(id bigint primary key, attributes jsonb);
insert into short_json select id,to_jsonb(s)-'id' from short_col s;
vacuum analyze;
select t, pg_size_pretty(pg_relation_size(t::regclass)) bang, pg_relation_size(t::regclass)/100000 byte_moi_dong from unnest(array['short_col','short_json']) t;
\echo '=== 4. Moi ->> mot lan detoast (10.000 document ~10 KB)'
select 'chi doc id' cau, buf('select id from p10') buffer union all select '1 truong ->>', buf($$select attributes->>'brand' from p10$$)
union all select '3 truong ->>', buf($$select attributes->>'brand',attributes->>'ram',attributes->>'views' from p10$$)
union all select '3 truong jsonb_to_record', buf($$select r.* from p10, jsonb_to_record(attributes) r(brand text,ram int,views int)$$);
