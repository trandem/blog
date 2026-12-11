CREATE USER 'debezium'@'%' IDENTIFIED BY 'dbz';
GRANT SELECT, RELOAD, SHOW DATABASES, LOCK TABLES, REPLICATION SLAVE, REPLICATION CLIENT
  ON *.* TO 'debezium'@'%';
-- User cho chuong trinh payload-gen ghi outbox qua JDBC
CREATE USER 'app'@'%' IDENTIFIED BY 'app';

CREATE DATABASE shop;
USE shop;
GRANT SELECT, INSERT, UPDATE, DELETE ON shop.* TO 'app'@'%';

-- Outbox luu payload dang JSON
CREATE TABLE outbox_json (
  id            CHAR(36)     NOT NULL PRIMARY KEY,
  aggregatetype VARCHAR(64)  NOT NULL,
  aggregateid   VARCHAR(64)  NOT NULL,
  type          VARCHAR(64)  NOT NULL,
  payload       JSON         NOT NULL,
  created_at    TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
);

-- Outbox luu payload dang protobuf (byte)
CREATE TABLE outbox_proto (
  id            CHAR(36)     NOT NULL PRIMARY KEY,
  aggregatetype VARCHAR(64)  NOT NULL,
  aggregateid   VARCHAR(64)  NOT NULL,
  type          VARCHAR(64)  NOT NULL,
  payload       LONGBLOB     NOT NULL,
  created_at    TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
);

-- Bang cho bai do thong luong: 100.000 dong, moi lan UPDATE ca bang la 100.000 ban ghi binlog
CREATE TABLE bench (
  id         BIGINT       NOT NULL PRIMARY KEY,
  sku        VARCHAR(32)  NOT NULL,
  name       VARCHAR(255) NOT NULL,
  price      BIGINT       NOT NULL,
  stock      INT          NOT NULL,
  note       VARCHAR(255) NOT NULL,
  updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3)
);

SET SESSION cte_max_recursion_depth = 200000;
INSERT INTO bench (id, sku, name, price, stock, note)
WITH RECURSIVE seq(n) AS (SELECT 1 UNION ALL SELECT n + 1 FROM seq WHERE n < 100000)
SELECT n, CONCAT('SKU-', LPAD(n, 6, '0')), CONCAT('San pham so ', n), 100000 + n, n % 500,
       'Ghi chu mau de moi dong co kich thuoc gan voi bang that'
FROM seq;
