-- Cung du lieu voi schema-mysql.sql.
DROP TABLE IF EXISTS orders;
CREATE TABLE orders (
  id         bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  shop_id    int NOT NULL,
  status     text NOT NULL,
  total      bigint NOT NULL,
  created_at timestamp(0) NOT NULL,
  updated_at timestamp(0) NOT NULL,
  note       text NOT NULL DEFAULT ''
);
INSERT INTO orders (shop_id, status, total, created_at, updated_at, note)
SELECT 1 + (hashint8(n) & 1048575) % 20,
       CASE WHEN n % 100 = 0 THEN 'PENDING' ELSE 'DONE' END,
       10000 + (n * 104729) % 900000,
       timestamp '2026-01-01 00:00:00' + ((n - 1) / :ties) * interval '1 second',
       CASE WHEN n > :rows - 20000 THEN timestamp '2027-01-01 00:00:00'
            ELSE timestamp '2026-01-01 01:00:00' + ((n - 1) / :ties) * interval '1 second' END,
       repeat('x', 80)
FROM generate_series(1, :rows::bigint) n ORDER BY n;
CREATE INDEX idx_shop_created ON orders (shop_id, created_at);
VACUUM ANALYZE orders;
