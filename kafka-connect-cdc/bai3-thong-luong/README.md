# Bài 3: thông lượng của source connector và message quá lớn

Lab cho bài "Kafka Connect: thông lượng của source connector và message quá lớn" (bộ bài Kafka Connect trên Backend Internal). Dùng chung cụm Docker của thư mục cha.

## Chuẩn bị

Từ thư mục `kafka-connect-cdc`:

```bash
source lib.sh
docker compose up -d --wait
sql < bai3-thong-luong/sql/init.sql                       # bảng outbox_json, outbox_proto, bench (100.000 dòng)
docker build -t payload-gen:1.0 bai3-thong-luong/payload-gen
docker run --rm payload-gen:1.0 sizes                       # kích thước payload JSON và protobuf
```

`payload-gen` là chương trình Java sinh cùng một payload `product_request` (sản phẩm có 20 thuộc tính, 4 biến thể, 4 ảnh, mô tả dài) ở hai dạng JSON và protobuf. Schema protobuf nằm ở `payload-gen/src/main/proto/product_request.proto`. Image build bằng Dockerfile nhiều giai đoạn, không cần Maven hay JDK trên máy.

## 1. Bốn giới hạn kích thước

```bash
bash bai3-thong-luong/size-limits.sh
```

Gửi một message JSON 1000 sản phẩm (2.538.913 byte) bằng `kafka-console-producer` qua sáu cấu hình: mặc định; nén zstd; `max.request.size` 5 MB; `max.request.size` 5 MB kèm zstd; topic `max.message.bytes` 5 MB; consumer mặc định đọc lại. Script in lỗi của từng ca và dung lượng trên disk.

Lưu ý: `kafka-console-producer` ghi đè `compression.type` bằng tùy chọn `--compression-codec` của chính nó, nên các ca nén phải dùng `--compression-codec zstd`. Script đã làm đúng như vậy.

## 2. Message quá lớn qua connector outbox

```bash
bash bai3-thong-luong/outbox-size.sh
```

- **A:** Một lần import 1000 sản phẩm thành 1 event, ở `outbox_json` và `outbox_proto`. Cả hai task `FAILED` vì vượt `max.request.size`.
- **B:** Nâng `producer.override.max.request.size` (task vẫn lỗi, lần này ở broker), rồi nâng `max.message.bytes` của topic bằng `kafka-configs.sh --alter` và restart task.
- **C:** Cắt thành 5 event × 200 sản phẩm với hạn mức mặc định, ở bốn connector: JSON, protobuf, JSON + zstd, protobuf + zstd. In dung lượng thật trên disk của từng topic.

Connector outbox cho protobuf dùng `ByteArrayConverter` và phải đặt `include.schema.changes=false`, nếu không task dừng với `Invalid schema type for ByteArrayConverter: STRUCT` (record đổi schema của Debezium đi qua `EventRouter` nguyên dạng `Struct`).

## 3. Thông lượng theo cấu hình producer

```bash
bash bai3-thong-luong/bench.sh 5 3      # độ trễ mạng 5 ms, 3 lượt
bash bai3-thong-luong/bench.sh 0 3      # không thêm độ trễ
```

Mỗi lượt: tạo connector mới (`snapshot.mode=no_data`), `stop`, chạy `UPDATE` cả 100.000 dòng của `shop.bench` (100.000 bản ghi binlog), `resume`, chờ đủ 100.000 message, rồi tính thông lượng từ `LogAppendTime` (thời điểm broker ghi nhận) của message đầu và message cuối. Năm cấu hình:

| Tên | Cấu hình |
|---|---|
| `default-p1` | Mặc định của Connect (in-flight 1, idempotence tắt), topic 1 partition |
| `default` | Mặc định của Connect, topic 6 partition |
| `inflight5` | `producer.override.enable.idempotence=true`, `producer.override.max.in.flight.requests.per.connection=5` |
| `batch256k` | `producer.override.batch.size=262144`, `producer.override.linger.ms=20` |
| `both` | Cả hai dòng trên |

Độ trễ mạng được thêm bằng `tc netem` trong network namespace của container `kafka` (một container `alpine` tạm có quyền `NET_ADMIN`), để mô phỏng Connect và Kafka nằm ở hai máy, hai zone khác nhau. Script tự gỡ độ trễ khi chạy xong.

Mỗi lượt dùng tên connector và tên topic riêng (có dấu thời gian): Connect giữ offset theo tên connector kể cả sau khi xóa connector, nên dùng lại tên cũ thì connector đọc tiếp từ offset của lần chạy trước và đếm lẫn dữ liệu cũ.

## Môi trường đã chạy

Docker Desktop 20.10.17 trên Windows 10, VM Docker 5 CPU và 3,4 GiB RAM, AMD Ryzen 5 3600. `apache/kafka:4.3.1`, `quay.io/debezium/connect:3.6.3.Final` (Kafka Connect 4.3.0), `mysql:8.0.41`. Chạy ngày 2026-11-21. Cả cụm nằm trên một máy, nên số thông lượng tuyệt đối không dùng để so với production; chỉ dùng để so các cấu hình với nhau.
