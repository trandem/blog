TRUNCATE invoices, shops CASCADE;
INSERT INTO shops (id, name) SELECT n, 'shop ' || n FROM generate_series(1, 5) n;
