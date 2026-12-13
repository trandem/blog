DROP TABLE IF EXISTS demo_orders;
CREATE TABLE demo_orders (
  id         BIGINT PRIMARY KEY AUTO_INCREMENT,
  created_at DATETIME NOT NULL
);

-- 1.000 đơn, mỗi giây có 50 đơn
INSERT INTO demo_orders (created_at)
WITH RECURSIVE seq (n) AS (
  SELECT 1 UNION ALL SELECT n + 1 FROM seq WHERE n < 1000
)
SELECT '2026-01-01 00:00:00' + INTERVAL FLOOR((n - 1) / 50) SECOND FROM seq;

-- Đếm số đơn có mặt ở cả trang 1 lẫn trang 2
SELECT COUNT(*) AS don_bi_lap
FROM (SELECT id FROM demo_orders ORDER BY created_at DESC LIMIT 20 OFFSET 0)  trang_1
JOIN (SELECT id FROM demo_orders ORDER BY created_at DESC LIMIT 20 OFFSET 20) trang_2 USING (id);

SELECT COUNT(*) AS don_bi_lap_khi_them_id
FROM (SELECT id FROM demo_orders ORDER BY created_at DESC, id DESC LIMIT 20 OFFSET 0)  trang_1
JOIN (SELECT id FROM demo_orders ORDER BY created_at DESC, id DESC LIMIT 20 OFFSET 20) trang_2 USING (id);
