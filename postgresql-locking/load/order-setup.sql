-- 10.000 dong, 200 shop x 50 dong. id cua mot shop cach deu 200 nen nam rai tren nhieu page.
SET client_min_messages = warning;
DROP TABLE IF EXISTS stock;
CREATE TABLE stock (id int PRIMARY KEY, shop_id int NOT NULL, qty int NOT NULL);
INSERT INTO stock SELECT n, 1 + (n - 1) % 200, 0 FROM generate_series(1, 10000) n;
CREATE INDEX idx_stock_shop ON stock (shop_id);
VACUUM ANALYZE stock;
