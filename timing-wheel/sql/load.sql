-- 5 triệu deal: 4 triệu đã kết thúc, 200.000 đang chạy, 800.000 đang chờ.
-- 100.000 deal cuối (id trên 4.900.000) là nhóm sẽ cùng đến giờ trong phép đo.
SET SESSION sql_log_bin = 0;
DROP TABLE IF EXISTS deals, products, deal_orders, seq;

CREATE TABLE seq (n INT PRIMARY KEY);
INSERT INTO seq
WITH RECURSIVE s(n) AS (SELECT 1 UNION ALL SELECT n + 1 FROM s WHERE n < 1000000)
SELECT n FROM s;

CREATE TABLE products (
  id         BIGINT PRIMARY KEY,
  name       VARCHAR(100) NOT NULL,
  base_price INT NOT NULL,
  price      INT NOT NULL,
  available  TINYINT NOT NULL DEFAULT 1
);
INSERT INTO products
SELECT n, CONCAT('San pham ', n), 100000 + CRC32(n) % 900000, 100000 + CRC32(n) % 900000, 1 FROM seq;

CREATE TABLE deals (
  id         BIGINT PRIMARY KEY AUTO_INCREMENT,
  product_id BIGINT NOT NULL,
  deal_price INT NOT NULL,
  start_at   DATETIME NOT NULL,
  end_at     DATETIME NOT NULL,
  status     VARCHAR(10) NOT NULL,          -- scheduled, running, paused, ended
  priority   INT NOT NULL DEFAULT 100,
  qty_max    INT NOT NULL,
  qty_sold   INT NOT NULL DEFAULT 0,
  updated_at DATETIME NOT NULL
);

-- 4 triệu deal đã kết thúc trong hai năm qua
INSERT INTO deals SELECT n,           1 + CRC32(n)           % 1000000, 90000, NOW() - INTERVAL 30 + CRC32(n)           % 700 DAY, NOW() - INTERVAL 10 + CRC32(n)           % 20 DAY, 'ended', 100, 100, 10, NOW() FROM seq;
INSERT INTO deals SELECT n + 1000000, 1 + CRC32(n + 1000000) % 1000000, 90000, NOW() - INTERVAL 30 + CRC32(n + 1000000) % 700 DAY, NOW() - INTERVAL 10 + CRC32(n + 1000000) % 20 DAY, 'ended', 100, 100, 10, NOW() FROM seq;
INSERT INTO deals SELECT n + 2000000, 1 + CRC32(n + 2000000) % 1000000, 90000, NOW() - INTERVAL 30 + CRC32(n + 2000000) % 700 DAY, NOW() - INTERVAL 10 + CRC32(n + 2000000) % 20 DAY, 'ended', 100, 100, 10, NOW() FROM seq;
INSERT INTO deals SELECT n + 3000000, 1 + CRC32(n + 3000000) % 1000000, 90000, NOW() - INTERVAL 30 + CRC32(n + 3000000) % 700 DAY, NOW() - INTERVAL 10 + CRC32(n + 3000000) % 20 DAY, 'ended', 100, 100, 10, NOW() FROM seq;

-- 1 triệu deal còn hiệu lực, mỗi sản phẩm một deal, mốc giờ nằm trong 15 ngày tới và rơi vào giờ tròn
INSERT INTO deals
SELECT n + 4000000, n, 80000,
       IF(n <= 200000, NOW() - INTERVAL 1 + CRC32(n) % 3 DAY, DATE_FORMAT(NOW(), '%Y-%m-%d %H:00:00') + INTERVAL 24 + CRC32(n) % 336 HOUR),
       DATE_FORMAT(NOW(), '%Y-%m-%d %H:00:00') + INTERVAL 400 + CRC32(n) % 100 HOUR,
       IF(n <= 200000, 'running', 'scheduled'), 100, 100, 10, NOW()
FROM seq;
UPDATE products p JOIN deals d ON d.product_id = p.id AND d.status = 'running' SET p.price = d.deal_price;

ALTER TABLE deals ADD KEY idx_status_start (status, start_at), ADD KEY idx_status_end (status, end_at);

-- Đơn đã đặt theo deal, chỉ bản quét cũ dùng tới
CREATE TABLE deal_orders (
  id      BIGINT PRIMARY KEY AUTO_INCREMENT,
  deal_id BIGINT NOT NULL,
  qty     INT NOT NULL
);
INSERT INTO deal_orders (deal_id, qty) SELECT 4000001 + CRC32(n) % 1000000, 1 FROM seq;
ALTER TABLE deal_orders ADD KEY idx_deal (deal_id);

DROP TABLE seq;
ANALYZE TABLE deals, products, deal_orders;
SELECT status, COUNT(*) FROM deals GROUP BY status;
