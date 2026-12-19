-- Phan bo sung cho bai 2, chay sau load.sql.
SET SESSION sql_log_bin = 0;
-- Tinh lai theo san pham thi phai doc nhanh moi deal con mo cua san pham do
ALTER TABLE deals ADD KEY idx_product (product_id, status);
-- Gia am thi database tu choi: dung de tao mot deal lam hong ca lo
ALTER TABLE products ADD CONSTRAINT price_not_negative CHECK (price >= 0);

-- Mot dong duy nhat: instance nao dang giu quyen giao phieu, giu toi luc nao
CREATE TABLE leader (
  id         INT PRIMARY KEY,
  owner      VARCHAR(50) NOT NULL,
  expires_at DATETIME(3) NOT NULL
);
INSERT INTO leader VALUES (1, '', '2000-01-01');

-- So ghi doc lap: moi lan mot deal that su doi trang thai thi co mot dong o day
CREATE TABLE deal_audit (
  id         BIGINT PRIMARY KEY AUTO_INCREMENT,
  deal_id    BIGINT NOT NULL,
  from_status VARCHAR(10) NOT NULL,
  to_status  VARCHAR(10) NOT NULL,
  at         DATETIME(3) NOT NULL
);
ANALYZE TABLE deals, products;
