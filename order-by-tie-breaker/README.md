# Lab: ORDER BY thiếu cột unique

Kịch bản và số đo cho bài "ORDER BY thiếu cột unique: vì sao trang 2 lặp đơn của trang 1 và sót đơn khác". Chạy trên MySQL 8.0.41 và PostgreSQL 16.14.

## Chạy

Cần Docker và bash (Windows dùng Git Bash). Lab không mở cổng, không mount thư mục.

```bash
docker compose up -d --wait
docker compose exec -T mysql mysql -uroot -pdemo demo -t < quick-mysql.sql   # bản nhanh: 1.000 đơn
bash run.sh            # 5 câu query của API danh sách, lật 50 trang, kèm EXPLAIN
TIES=3 bash run.sh     # như trên, mỗi giây chỉ có 3 đơn
bash extra.sh          # các phép đo còn lại, khoảng 5 phút
docker compose down -v
```

## Dữ liệu

Bảng `orders` 1 triệu đơn, 20 shop, mỗi giây 50 đơn, index `(shop_id, created_at)`. 20.000 đơn mới nhất chung một `updated_at`, giả lập một câu `UPDATE` hàng loạt chạy ban đêm.

## extra.sh

| Phần | Nội dung |
|---|---|
| A | Job đồng bộ đơn đổi trong đêm của một shop, 100 đơn một trang |
| B | Job lật hết đơn của một shop, 500 đơn một trang |
| C | Chạy 20 lần cùng một câu lấy trang 1 |
| D | Có index `(created_at)`, MySQL đổi plan khi lật trang sâu |
| E | `UPDATE` 5 đơn xen giữa trang 1 và trang 2 |
| F | `LIMIT 1` trên PostgreSQL trước và sau khi thêm index |
| G | Chi phí khi thêm `id` vào `ORDER BY` |
| H | Đơn mới chen vào giữa hai trang, `ORDER BY` đã có `id` |

Kết quả nằm ở `results/`. Trên PostgreSQL, các câu chạy parallel query cho số khác nhau ở mỗi lần chạy. Trong kết quả, "sót" bằng số dòng nhận về trừ số đơn khác nhau.

`java/StableSort.java` nối `id` vào cuối `Sort` của Spring Data (đã chạy thử với spring-data-commons 3.5.4).

Máy đo: AMD Ryzen 5 3600, 16 GB RAM, Docker Desktop được cấp 5 CPU và 3,4 GB RAM.
