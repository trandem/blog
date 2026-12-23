set session cte_max_recursion_depth=1000000;
create table k(i int primary key); insert into k with recursive r as (select 1 i union all select i+1 from r where i<100000) select i from r;
create table phone(id bigint primary key, attributes json);
insert into phone select i,json_object('sku',concat('SKU-',i),'brand',if(crc32(i) mod 2,'Samsung',elt(i mod 3+1,'Apple','Xiaomi','Oppo')),'ram',4+(i mod 4)*4,'tags',json_array(i mod 100)) from k;
analyze table phone;
