\set s random(1, 4)
BEGIN;
SELECT id FROM stock WHERE shop_id = :s ORDER BY id FOR NO KEY UPDATE;
UPDATE stock SET qty = qty + 1 WHERE shop_id = :s;
COMMIT;
