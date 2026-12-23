# Lab: cột JSON trong MySQL và PostgreSQL

Kịch bản và số đo cho bài "Cột JSON trong MySQL và PostgreSQL: khi nào đáng dùng, khi nào là antipattern?". Chạy trên MySQL 8.0.41, PostgreSQL 18.6 và MongoDB 8.0.

Lab chỉ đếm khối lượng công việc (page, buffer, byte log, số dòng), không so thời gian, vì thời gian trên máy cá nhân không đại diện cho server.

## Chạy

Cần Docker và bash (Windows dùng Git Bash). Lab không mở cổng, không mount thư mục.

```bash
bash run-pg.sh                       # PostgreSQL, khoảng 1 phút
bash run-mysql.sh                    # MySQL, khoảng 2 phút (khởi động lại mysqld để cache lạnh)
docker compose up -d --wait mongo && docker compose exec -T mongo mongosh --quiet lab < mongo/index.js
docker compose down -v

cd update-cost && bash gen.sh        # sinh cùng một bộ document cho cả ba database
bash pg.sh; bash my.sh; bash mongo.sh
```

## Nội dung

| Mục trong kết quả | Phép đo |
|---|---|
| 1 | Đọc một sản phẩm 30 thuộc tính: ba bảng EAV so với một cột JSON |
| 2 | `SUM(price)` và `SELECT *` khi cột JSON nằm chung bảng chính, document 0,2 KB, 3,6 KB, 11 KB |
| 3 | Dung lượng khi tên key lặp lại ở từng dòng |
| 4 | Mỗi `->>` có đọc lại document không |
| 5 | Planner PostgreSQL ước lượng số dòng, trước và sau `CREATE STATISTICS`; bẫy collation của functional index trên MySQL |
| 6 | Kích thước B-tree trên biểu thức và GIN, câu `WHERE` nào dùng được index |
| 7 | `HOT update` khi có index trên cột `jsonb` |
| 8 | Nối 2.000 phần tử vào mảng trong JSON so với bảng con |
| 9 | Các bẫy không báo lỗi: `CHECK` ra `NULL`, `jsonb_set` với `NULL`, JSON `null` trên MySQL |
| 10 | Binlog MySQL với `PARTIAL_JSON` kèm `FULL`, `NOBLOB`, `MINIMAL` |
| `update-cost/` | Byte log mỗi lần sửa một trường nhỏ trong document 4 KB, 10 KB, 100 KB trên ba database |

## Chi phí sửa trường `views` (byte log mỗi lần sửa)

| Document | PostgreSQL WAL | MySQL redo | MySQL binlog mặc định | MySQL binlog `PARTIAL_JSON` + `MINIMAL` | MongoDB journal (gồm oplog) |
|---|---|---|---|---|---|
| 4 KB | 417 | 9.561 | 8.565 | 308 | 445 |
| 10 KB | 5.579 | 676 | 21.401 | 309 | 446 |
| 100 KB | 50.463 | 739 | 218.551 | 310 | 447 |

Kết quả gốc nằm ở `results/`. Lab dùng `fsync` nới lỏng và tắt `autovacuum` để số đo lặp lại được, không dùng cấu hình này trên production.

Máy đo: AMD Ryzen 5 3600, 16 GB RAM, Docker Desktop được cấp 5 CPU và 3,4 GB RAM.
