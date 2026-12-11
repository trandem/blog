# Bài 4: viết source connector riêng, gửi bằng nhiều producer

Lab cho bài "Viết source connector riêng: dùng Kafka Connect làm vỏ, tự gửi bằng nhiều producer" (bộ bài Kafka Connect trên Backend Internal).

`minicdc` là một source connector tối giản (khoảng 300 dòng Java) viết lại theo thiết kế trong bài:

- **`MiniCdcSourceConnector`:** Khai báo cấu hình bằng `ConfigDef`, luôn chia cho 1 task.
- **`MiniCdcSourceTask`:** Đọc binlog bằng `mysql-binlog-connector-java`, đọc schema hiện tại của bảng qua JDBC, chuyển mỗi dòng thay đổi thành JSON rồi gửi bằng `producer.count` producer tự tạo, chọn producer theo `hash(key) mod N`. `poll()` mỗi giây trả về đúng một record rỗng vào topic `minicdc.checkpoints`, mang `sourceOffset` là vị trí binlog an toàn: cuối transaction mới nhất mà mọi event tới đó đã được broker xác nhận.

Bản này chỉ để minh họa: một bảng, cột đầu tiên là khóa chính, không snapshot, không schema history, không failover theo GTID.

## Chạy

Từ thư mục `kafka-connect-cdc`:

```bash
source lib.sh
# Build image Connect có sẵn plugin minicdc (Dockerfile nhiều giai đoạn, không cần Maven trên máy)
docker compose -f docker-compose.yml -f bai4-connector-rieng/compose.yml up -d --build --wait
sql < bai3-thong-luong/sql/init.sql          # dùng lại bảng shop.bench 100.000 dòng của bài 3
connect GET /connector-plugins | tr ',' '\n' | grep minicdc
```

Tạo một connector và xem dữ liệu:

```bash
put_config minicdc bai4-connector-rieng/connectors/minicdc.json
sql -e "UPDATE shop.bench SET stock = stock + 1 WHERE id <= 3;"
topic minicdc.shop.bench
connect GET /connectors/minicdc/offsets       # vị trí binlog lưu qua record rỗng
```

## Đo thông lượng

```bash
bash bai4-connector-rieng/bench.sh 5 3
```

Ba cấu hình, cùng cách đo với bài 3 (100.000 bản ghi binlog dồn sẵn khi connector `STOPPED`, thông lượng tính từ `LogAppendTime`):

| Tên | Cấu hình |
|---|---|
| `p1-inflight1` | 1 producer, in-flight 1, idempotence tắt |
| `p4-inflight1` | 4 producer, mỗi producer in-flight 1, idempotence tắt (thiết kế gốc) |
| `p1-inflight5` | 1 producer, in-flight 5, idempotence bật |

Trước khi `stop`, script ghi một transaction nhỏ vào bảng `shop.warmup` để connector có offset đầu tiên. Không có offset thì `minicdc` bắt đầu từ vị trí binlog hiện tại và bỏ qua dữ liệu dồn sẵn.

## Dọn

```bash
docker compose -f docker-compose.yml -f bai4-connector-rieng/compose.yml down
```

## Môi trường đã chạy

Như bài 3. Plugin build với `connect-api` và `kafka-clients` 4.3.0 (scope `provided`, worker đã có sẵn), `mysql-binlog-connector-java` 0.30.1, `mysql-connector-j` 8.4.0, chạy trên Java 25 của image Debezium.
