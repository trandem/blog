\set s random(1, 5)
BEGIN;
SELECT invoice_used FROM shops WHERE id = :s FOR NO KEY UPDATE;
INSERT INTO invoices (shop_id, code) VALUES (:s, gen_random_uuid()::text);
\sleep 5 ms
UPDATE shops SET invoice_used = invoice_used + 1 WHERE id = :s;
COMMIT;
