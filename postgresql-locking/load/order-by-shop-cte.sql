\set s random(1, 4)
WITH locked AS (SELECT id FROM stock WHERE shop_id = :s ORDER BY id FOR NO KEY UPDATE)
UPDATE stock SET qty = qty + 1 FROM locked WHERE stock.id = locked.id;
