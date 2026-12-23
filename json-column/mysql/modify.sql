select '=== 8. MySQL: noi 2.000 lan doi gia vao mang trong JSON so voi bang con (redo + binlog, byte)' as '';
drop table if exists hist_json,hist_row,nb; drop procedure if exists hist_test; drop procedure if exists bl;
create table hist_json(id int primary key, attributes json); insert into hist_json values(1,'{"price_history":[]}');
create table hist_row(id bigint auto_increment primary key, product_id int, at datetime, price int, by_user varchar(30), key(product_id,at));
delimiter //
create procedure hist_test() begin declare i int default 1; declare l0,b0,l1,b1,l2,b2 bigint;
 select storage_engines->>'$.InnoDB.LSN', `local`->>'$.binary_log_position' into l0,b0 from performance_schema.log_status;
 while i<=2000 do update hist_json set attributes=json_array_append(attributes,'$.price_history',json_object('at','2026-12-24T10:00:00Z','price',100000+i,'by',concat('user_',left(md5(i),8)))) where id=1; set i=i+1; end while;
 select storage_engines->>'$.InnoDB.LSN', `local`->>'$.binary_log_position' into l1,b1 from performance_schema.log_status; set i=1;
 while i<=2000 do insert into hist_row(product_id,at,price,by_user) values(1,now(),100000+i,concat('user_',left(md5(i),8))); set i=i+1; end while;
 select storage_engines->>'$.InnoDB.LSN', `local`->>'$.binary_log_position' into l2,b2 from performance_schema.log_status;
 select 'mang trong JSON' cach, round((l1-l0)/1048576,1) redo_mb, round((b1-b0)/1048576,1) binlog_mb union all select 'bang con', round((l2-l1)/1048576,1), round((b2-b1)/1048576,1); end//
create procedure bl(lbl varchar(60)) begin declare i int default 1; declare b0,b1 bigint;
 select `local`->>'$.binary_log_position' into b0 from performance_schema.log_status;
 while i<=100 do update p10 set attributes=json_set(attributes,'$.views',cast(json_extract(attributes,'$.views') as signed)+1) where id=i; set i=i+1; end while;
 select `local`->>'$.binary_log_position' into b1 from performance_schema.log_status; select lbl cau_hinh, (b1-b0) div 100 binlog_byte_moi_update; end//
delimiter ;
call hist_test();
select '=== 10. MySQL: binlog khi sua views trong document ~10 KB' as '';
call bl('mac dinh (FULL)');
set session binlog_row_value_options='PARTIAL_JSON'; call bl('PARTIAL_JSON + FULL');
set session binlog_row_image='NOBLOB'; call bl('PARTIAL_JSON + NOBLOB');
set session binlog_row_image='MINIMAL'; call bl('PARTIAL_JSON + MINIMAL');
