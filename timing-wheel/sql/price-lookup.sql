-- Chi nap phan ma cau "gia lech" can: khong can load.sql, khoang 2 phut, chiem khoang 1 GB.
-- products_wide giong scan-mixed.sql. Deal: 200.000 dang chay nam rai rac giua 800.000 dang cho, san pham rai rac.
SET SESSION sql_log_bin = 0;
DROP TABLE IF EXISTS deals_mixed, products_wide, seq;
CREATE TABLE seq (n INT PRIMARY KEY);
INSERT INTO seq WITH RECURSIVE s(n) AS (SELECT 1 UNION ALL SELECT n + 1 FROM s WHERE n < 1000000) SELECT n FROM s;

CREATE TABLE products_wide (
  id         BIGINT PRIMARY KEY,
  name       VARCHAR(100) NOT NULL,
  base_price INT NOT NULL,
  price      INT NOT NULL,
  available  TINYINT NOT NULL DEFAULT 1,
  attributes VARCHAR(1000) NOT NULL
);
INSERT INTO products_wide SELECT n, CONCAT('San pham ', n), 100000 + CRC32(n) % 900000, 100000 + CRC32(n) % 900000, 1, RPAD(MD5(n), 640, MD5(n + 1)) FROM seq ORDER BY n;

CREATE TABLE deals_mixed (
  id         BIGINT PRIMARY KEY AUTO_INCREMENT,
  product_id BIGINT NOT NULL,
  deal_price INT NOT NULL,
  start_at   DATETIME NOT NULL,
  end_at     DATETIME NOT NULL,
  status     VARCHAR(10) NOT NULL,
  qty_max    INT NOT NULL,
  qty_sold   INT NOT NULL DEFAULT 0
);
INSERT INTO deals_mixed (product_id, deal_price, start_at, end_at, status, qty_max, qty_sold)
SELECT 1 + CRC32((n + 4000000) * 7) % 1000000, 80000, NOW() + INTERVAL IF(n <= 200000, -1, 5) DAY, NOW() + INTERVAL 15 DAY, IF(n <= 200000, 'running', 'scheduled'), 100, 10
FROM seq ORDER BY CRC32(n);
DROP TABLE seq;
UPDATE products_wide p JOIN deals_mixed d ON d.product_id = p.id AND d.status = 'running' SET p.price = d.deal_price;
ALTER TABLE deals_mixed ADD KEY idx_status_product (status, product_id, deal_price);
ANALYZE TABLE deals_mixed, products_wide;
