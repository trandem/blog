\set s random(1, 4)
UPDATE stock SET qty = qty + 1 WHERE shop_id = :s;
