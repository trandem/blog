-- Du lieu dung chung cho moi kich ban: 3 shop, moi shop mot hoa don nhap.
SET client_min_messages = warning;
CREATE EXTENSION IF NOT EXISTS pageinspect;
CREATE EXTENSION IF NOT EXISTS pgrowlocks;
DROP TABLE IF EXISTS invoices, shops CASCADE;

CREATE TABLE shops (
  id           int PRIMARY KEY,
  name         text NOT NULL,
  invoice_used int  NOT NULL DEFAULT 0
);

CREATE TABLE invoices (
  id      bigserial PRIMARY KEY,
  shop_id int  NOT NULL REFERENCES shops (id),
  code    text NOT NULL UNIQUE,
  status  text NOT NULL DEFAULT 'draft',
  amount  int  NOT NULL DEFAULT 0
);
CREATE INDEX idx_invoices_shop ON invoices (shop_id);

INSERT INTO shops (id, name) VALUES (10, 'shop 10'), (20, 'shop 20'), (30, 'shop 30');
INSERT INTO invoices (shop_id, code, amount) VALUES
  (10, 'HD-01', 100),   -- id = 1
  (20, 'HD-02', 200),   -- id = 2
  (30, 'HD-03', 300);   -- id = 3
