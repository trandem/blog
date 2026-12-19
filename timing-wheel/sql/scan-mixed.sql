-- Ban sao cua du lieu bai 1 gan voi server that hon, chay sau load.sql, khoang 10 phut.
-- Deal dang chay nam rai rac giua cac deal khac, san pham cua deal cung rai rac, dong san pham rong khoang 700 byte, dong deal co cot ghi chu.
SET SESSION sql_log_bin = 0;
DROP TABLE IF EXISTS deals_mixed, products_wide;
CREATE TABLE products_wide (
  id         BIGINT PRIMARY KEY,
  name       VARCHAR(100) NOT NULL,
  base_price INT NOT NULL,
  price      INT NOT NULL,
  available  TINYINT NOT NULL DEFAULT 1,
  attributes VARCHAR(1000) NOT NULL
);
INSERT INTO products_wide SELECT id, name, base_price, base_price, available, RPAD(MD5(id), 640, MD5(id + 1)) FROM products ORDER BY id;

CREATE TABLE deals_mixed (
  id         BIGINT PRIMARY KEY AUTO_INCREMENT,
  product_id BIGINT NOT NULL,
  deal_price INT NOT NULL,
  start_at   DATETIME NOT NULL,
  end_at     DATETIME NOT NULL,
  status     VARCHAR(10) NOT NULL,
  priority   INT NOT NULL DEFAULT 100,
  qty_max    INT NOT NULL,
  qty_sold   INT NOT NULL DEFAULT 0,
  updated_at DATETIME NOT NULL,
  note       VARCHAR(500) NOT NULL
);
INSERT INTO deals_mixed (product_id, deal_price, start_at, end_at, status, priority, qty_max, qty_sold, updated_at, note)
SELECT 1 + CRC32(id * 7) % 1000000, deal_price, start_at, end_at, status, priority, qty_max, qty_sold, updated_at, RPAD('', 150, MD5(id))
FROM deals ORDER BY CRC32(id);
UPDATE products_wide p JOIN deals_mixed d ON d.product_id = p.id AND d.status = 'running' SET p.price = d.deal_price;

ALTER TABLE deals_mixed
  ADD KEY idx_status (status),                                      -- chi co status, de so sanh
  ADD KEY idx_status_start (status, start_at),                      -- toi gio bat
  ADD KEY idx_status_end (status, end_at),                          -- toi gio tat
  ADD KEY idx_status_product (status, product_id, deal_price);      -- gia lech: deals la bang duyet, products la bang tra theo khoa chinh
ANALYZE TABLE deals_mixed, products_wide;
