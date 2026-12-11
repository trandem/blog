# Lab: PostgreSQL locking deep dive

Kịch bản và số đo cho bài "PostgreSQL locking deep dive: INSERT, UPDATE, DELETE khóa những gì, và cách tránh deadlock". Chạy trên PostgreSQL 16.14.

## Chạy

Cần Docker và bash (Windows dùng Git Bash). Lab không mở cổng, không mount thư mục.

```bash
docker compose up -d --wait
bash run.sh           # mọi kịch bản trong scenarios/, kết quả ghi vào results/
bash run.sh 01 13     # chỉ các kịch bản có tên bắt đầu bằng 01, 13
bash matrix.sh        # bảng xung đột của bốn chế độ row lock
bash storage.sh       # khóa 1 dòng và 1 triệu dòng, kill -9 database khi đang giữ khóa
bash load.sh order    # chạy tải: thứ tự khóa theo access path, khoảng 2 phút
bash load.sh fk       # chạy tải: deadlock do foreign key, khoảng 5 phút
docker compose down -v
```

## Kịch bản

Mỗi file trong `scenarios/` là một kịch bản nhiều session. `A> câu lệnh` gửi câu lệnh cho session A, `@sleep 1.5` nghỉ 1,5 giây, dòng bắt đầu bằng `#` là ghi chú. Các bước cách nhau 0,4 giây (đổi bằng biến `STEP`), nên thứ tự dòng trong kết quả là thứ tự thời gian. Mỗi kịch bản bắt đầu bằng `schema.sql`.

| File | Nội dung |
|---|---|
| `01-xmax` | `xmax` khi khóa, sau commit, sau rollback, khi UPDATE |
| `02-queue` | Ba session cùng sửa một dòng, đọc `pg_locks` và `pg_blocking_pids` |
| `03-pham-vi-khoa` | Chỉ khóa dòng khớp, không có gap lock |
| `04-thu-tu-khoa` | Thứ tự khóa theo access path, xem bằng `RETURNING` |
| `05-read-committed` | Chờ xong kiểm tra lại WHERE, `UPDATE 0` vẫn giữ khóa |
| `06-repeatable-read` | Lỗi 40001 |
| `07-han-muc-ba-muc` | Cùng một kịch bản hạn mức ở ba isolation level |
| `08-insert-unique` | INSERT trùng unique key, deadlock giữa hai câu INSERT |
| `09-on-conflict` | `ON CONFLICT` khóa gì |
| `10-foreign-key` | Foreign key khóa dòng cha, multixact |
| `11-deadlock-foreign-key` | INSERT dòng con rồi `FOR UPDATE` dòng cha |
| `12-deadlock-timeout` | Bên nào bị hủy khi deadlock, `lock_timeout` |
| `13-tu-deadlock` | Một câu UPDATE tự deadlock |

## Chạy tải

- **`load.sh order`:** Bảng `stock` 10.000 dòng, 200 shop, mỗi shop 50 dòng. 8 client, 200 transaction, sửa ngẫu nhiên 4 shop. Dòng "kiem tra" so tổng `qty` với số transaction thành công.
- **`load.sh fk`:** 5 shop, 8 client, 800 transaction, nghỉ 5 ms giữa INSERT và câu sau.

Máy đo: AMD Ryzen 5 3600, 16 GB RAM, Docker Desktop được cấp 5 CPU và 3,4 GB RAM.

## Chứng cứ bổ sung

- **`bash disk.sh`:** Đọc thẳng byte `xmax` trong file dữ liệu trên disk, trước và sau checkpoint, kèm bản ghi khóa trong WAL.
- **`bash control.sh`:** Đối chứng cho câu UPDATE tự deadlock, năm ca, mặc định chạy 5 lần mỗi ca (`RUNS=1 bash control.sh` để chạy nhanh).
- **`bash mysql-compare.sh`:** Đối chiếu hành vi của MySQL 8.0.41, tự bật và tắt container MySQL.
- **Kịch bản 14, 15:** Khóa dòng ở ba isolation level; nhìn trực tiếp thứ tự khóa.
