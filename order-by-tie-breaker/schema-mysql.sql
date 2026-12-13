-- @rows don, moi giay @ties don, 20 shop tron deu trong tung giay.
-- 20.000 don moi nhat da duoc job dem dong bang mot cau UPDATE, nen chung mot updated_at.
DROP TABLE IF EXISTS orders;
CREATE TABLE orders (
  id         BIGINT PRIMARY KEY AUTO_INCREMENT,
  shop_id    INT NOT NULL,
  status     VARCHAR(20) NOT NULL,
  total      BIGINT NOT NULL,
  created_at DATETIME NOT NULL,          -- fsp = 0: chi luu toi giay
  updated_at DATETIME NOT NULL,
  note       VARCHAR(200) NOT NULL DEFAULT ''
) ENGINE=InnoDB;
SET SESSION cte_max_recursion_depth = 100000000;
INSERT INTO orders (shop_id, status, total, created_at, updated_at, note)
WITH RECURSIVE seq(n) AS (SELECT 1 UNION ALL SELECT n + 1 FROM seq WHERE n < @rows)
SELECT 1 + CRC32(n) % 20,
       IF(n % 100 = 0, 'PENDING', 'DONE'),
       10000 + (n * 104729) % 900000,
       '2026-01-01 00:00:00' + INTERVAL FLOOR((n - 1) / @ties) SECOND,
       IF(n > @rows - 20000, '2027-01-01 00:00:00', '2026-01-01 01:00:00' + INTERVAL FLOOR((n - 1) / @ties) SECOND),
       REPEAT('x', 80)
FROM seq;
CREATE INDEX idx_shop_created ON orders (shop_id, created_at);
ANALYZE TABLE orders;
