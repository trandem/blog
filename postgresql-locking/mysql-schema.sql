DROP TABLE IF EXISTS invoices, stock;
CREATE TABLE invoices (
  id INT PRIMARY KEY AUTO_INCREMENT, shop_id INT NOT NULL, code VARCHAR(20) NOT NULL UNIQUE,
  status VARCHAR(20) NOT NULL DEFAULT 'draft', amount INT NOT NULL DEFAULT 0, KEY idx_invoices_shop (shop_id));
INSERT INTO invoices (shop_id, code, amount) VALUES (10, 'HD-01', 100), (20, 'HD-02', 200), (30, 'HD-03', 300);
