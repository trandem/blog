# Lab: lập lịch cho một triệu deal

Lab dùng chung cho hai bài. Phần đầu là bài 1, phần "Bài 2" nằm ở cuối file.

Code và số đo cho bài "Lập lịch cho một triệu deal (phần 1): từ quét database tới timing wheel". Java 17, MySQL 8.0.41, Redis 7.4, Netty 4.1.118.

## Chạy

Cần Docker và bash (Windows dùng Git Bash). Lab không mở cổng, không mount thư mục.

```bash
docker compose build
docker compose up -d --no-deps bench bench-1cpu

bash jmh.sh              # thêm, hủy, lấy lịch của từng cấu trúc, khoảng 12 phút
bash run.sh timers       # ba bộ hẹn giờ qua cùng một bộ kiểm tra, khoảng 25 phút
bash run.sh repeat       # nạp 2 triệu lịch, lặp 12 lượt cho mỗi bộ hẹn giờ, khoảng 40 phút
bash run.sh schedule     # gom deal theo mốc giờ, khoảng 30 giây

docker compose up -d --wait redis
bash run.sh redis        # sorted set với 2 triệu lịch, khoảng 1 phút

docker compose up -d --wait mysql
bash run.sh load         # nạp 5 triệu deal, khoảng 3 phút, chiếm khoảng 1 GB
bash run.sh deals        # 100.000 deal cùng đến giờ, 3 lượt, khoảng 25 phút
bash run.sh digest       # thời gian của từng câu SQL, khoảng 2 phút
bash run.sh naive        # bản quét cũ với đủ 100.000 deal, từ 20 tới 50 phút tùy disk
bash run.sh mixed        # bản dữ liệu nằm rải rác giống server, khoảng 10 phút
bash run.sh scan         # một lượt quét: câu 5 nhánh OR và câu đã tách, trên máy dev rồi trên disk chậm, khoảng 25 phút
bash run.sh loops        # bốn câu quét chạy song song trên disk chậm, khoảng 5 phút
bash run.sh pricedata    # dữ liệu gọn cho riêng câu giá lệch (ghi đè bảng của mixed), khoảng 3 phút, chiếm khoảng 1 GB
bash run.sh lookup       # products có cần thêm index (id, price) không, trên máy dev rồi trên disk chậm, khoảng 5 phút
bash run.sh reprice      # chi phí ghi khi price nằm trong index, dao động nhiều giữa các lượt
docker compose down -v
```

Các bài đo CPU (`jmh.sh`, `timers`, `repeat`, `schedule`) nên chạy lúc MySQL và Redis chưa bật. Kết quả nằm ở `results/`. Riêng `results/threads-repeat.txt` là kịch bản `threads` chạy thêm 3 lượt cho bản tối giản và 2 lượt cho Netty, vì độ trễ ở mức 5 triệu cặp mỗi giây dao động nhiều giữa các lượt.

## Trong `src/main/java/lab`

| File | Nội dung |
|---|---|
| `TimingWheel.java` | Hashed timing wheel tối giản, một thread chạm vào ngăn, phiếu giữ giờ hẹn tuyệt đối |
| `TimerChecks.java` | Cùng một bộ kiểm tra cho `own` (bản tối giản), `netty`, `jdk` (`ScheduledThreadPoolExecutor`) |
| `Structures.java`, `StructureBench.java` | Bốn cấu trúc trần (heap, `TreeMap` gom theo giờ, wheel một tầng, wheel nhiều tầng) và bài đo JMH |
| `DealSchedule.java`, `DealScheduleCheck.java` | Gom deal theo mốc giờ, mỗi mốc một lịch cho executor của JDK, kèm bài kiểm tra |
| `RedisZset.java` | Giữ lịch trong sorted set, lấy lô bằng Lua script |
| `DealBench.java` | 100.000 deal cùng đến giờ trên MySQL: bản quét cũ, bản quét viết tốt, lịch trong bộ nhớ |
| `ScanBench.java` | Một lượt quét khi chưa có deal nào tới giờ: câu gốc 5 nhánh `OR`, từng câu sau khi tách, chạy lần lượt, chạy song song |
| `ScanLoops.java` | Bốn câu quét chạy song song, mỗi câu một nhịp riêng, kèm bài đo deal đặt sát giờ |

## Kịch bản của `TimerChecks`

| Kịch bản | Câu hỏi |
|---|---|
| `cost` | Nạp tới 2 triệu lịch: đặt và hủy một lịch mất bao lâu trên thread gọi, GC dừng bao lâu, và tổng CPU là bao nhiêu khi tính cả thread hẹn giờ? |
| `threads` | 4 thread cùng đặt lịch 15 phút rồi hủy, ở năm mức tải từ 0,2 tới 5 triệu cặp mỗi giây: có theo kịp không, và các lịch khác trễ bao nhiêu? |
| `startup` | Một thread nạp 2 triệu lịch trong lúc bộ hẹn giờ đang chạy: có lịch nào sớm, trùng, mất? |
| `cdc` | 7 thread cùng đặt 700.000 lịch: như trên |
| `cpu` | Số thread tính toán gấp 4 lần số CPU: lệch giờ bao nhiêu? Chạy thêm một lượt trong container giới hạn 1 CPU |
| `freeze` | Thread hẹn giờ bị chiếm 3 giây, lịch đặt trong lúc đó có chạy sớm không? |
| `burst` | 500.000 lịch cùng một thời điểm, 1,5 triệu lịch khác nằm chờ: lịch cuối ra sau bao lâu? |
| `idle` | 2 triệu lịch nằm chờ: thread hẹn giờ tốn bao nhiêu CPU? |
| `backlog` | Nạp 2 triệu lịch rồi đặt thêm một lịch 1 giây: lịch đó trễ bao lâu ở từng mức tick? Netty chỉ nhận 100.000 lịch mỗi tick |
| `memory` | Mỗi lịch chiếm bao nhiêu byte heap? Giữ thêm map từ mã deal tới vé thì tốn bao nhiêu? |
| `far` | Lịch hẹn 2 năm, hẹn ngày 9999-12-31: có bị tràn số rồi chạy ngay không? |
| `cancel`, `race` | Hủy 90% lịch, và đặt xong hủy ngay (chỉ cho bản tối giản). `results/race-without-flag.txt` là kết quả khi bỏ dòng `t.cancelled = true` trong `TimingWheel.cancel` |

## Các chế độ của `DealBench`

| Chế độ | Cách tìm deal | Cách ghi |
|---|---|---|
| `naive N` | Một câu query 5 nhánh `OR` | Từng deal, 5 câu, tự commit |
| `poll W B MS` | W worker tự tìm bằng `SKIP LOCKED`, hỏi lại mỗi MS mili giây | Lô B, một transaction |
| `dispatch W B MS` | Một worker đi tìm, giao lô cho W worker | Như `poll` |
| `memory W B` | Lịch nằm sẵn trong timing wheel | Như `poll` |

`scan` đo riêng một lượt quét khi không có deal nào đến hạn.

## Dữ liệu của `DealBench`

5 triệu deal: 4 triệu đã kết thúc, 200.000 đang chạy, 800.000 đang chờ, trong đó 100.000 deal sẽ cùng đến giờ. Hai index `(status, start_at)` và `(status, end_at)`. MySQL để mặc định `innodb_flush_log_at_trx_commit=1`, `sync_binlog=1`, buffer pool 1 GB.

`results/old-library.txt` là kết quả của một thư viện hẹn giờ cũ chạy qua đúng bộ kiểm tra này. Code của thư viện không nằm trong lab.

Máy đo: AMD Ryzen 5 3600, Docker Desktop được cấp 5 CPU và 3,4 GB RAM.

---

# Bài 2: đưa timing wheel lên production

Code và số đo cho bài "Lập lịch cho một triệu deal (phần 2): đưa timing wheel lên production". Thêm Kafka 4.3.1 và Debezium 3.6.3 cho riêng kịch bản `gap`.

```bash
docker compose build
docker compose up -d --no-deps bench
bash run.sh late         # deal cũ không chịu tắt khi phiếu bị xử lý trễ, vài giây

docker compose up -d --wait mysql
bash run.sh load         # 5 triệu deal, như bài 1
bash run.sh load2        # index theo sản phẩm, bảng leader, bảng audit, khoảng 1 phút
bash run.sh peak         # 100.000 deal cùng giờ, 13 cấu hình x 3 lượt, khoảng 25 phút
bash run.sh small        # việc lẻ, deal chồng giờ, deal hỏng, phiếu chạy sớm, khoảng 30 phút
bash run.sh failover     # leader gặp sự cố giữa lúc cao điểm, 7 kịch bản x 3 lượt, khoảng 35 phút
bash run.sh handover     # đổi leader ngay quanh 0h, 7 thời điểm, khoảng 8 phút
bash run.sh gap          # vừa nạp vừa có người sửa deal, cần Kafka và Debezium, khoảng 8 phút
bash run.sh pricedata    # dữ liệu gọn cho riêng câu giá lệch (ghi đè bảng của mixed), khoảng 3 phút, chiếm khoảng 1 GB
bash run.sh lookup       # products có cần thêm index (id, price) không, trên máy dev rồi trên disk chậm, khoảng 5 phút
bash run.sh reprice      # chi phí ghi khi price nằm trong index, dao động nhiều giữa các lượt
docker compose down -v
```

Muốn chạy lại các bài đo của bài 1 thì nạp lại dữ liệu bằng `load`, vì `load2` thêm một index vào bảng `deals`.

| File | Nội dung |
|---|---|
| `Recompute.java` | Trạng thái đúng của mọi deal thuộc một sản phẩm tại một thời điểm, hàm thuần |
| `LateStartCheck.java` | Phiếu bật B chạy trễ 0 tới 180 giây: so làm theo lệnh với tính lại |
| `PeakBench.java` | Giờ cao điểm, việc lẻ, deal chồng giờ, deal hỏng, phiếu chạy sớm, câu đối soát |
| `Instance.java` | Một instance đầy đủ: nạp lịch, giữ lease, đối soát lúc lên thay, worker tính lại rồi ghi |
| `StartupGap.java` | Nạp 1 triệu deal trong lúc có người sửa, so lịch trong bộ nhớ với database |

| Kịch bản của `failover` | Chuyện gì xảy ra với leader, 0,7 giây sau khi 100.000 deal tới giờ |
|---|---|
| `none` | Không có sự cố, để so sánh |
| `term` | Tắt êm: chờ lô đang ghi xong, trả lease |
| `kill` | `kill -9`, bên dự phòng chờ lease 5 giây hết hạn rồi lên thay |
| `restart` | Chỉ có một instance, `kill -9` rồi bật lại ngay |
| `stop` | Đứng 15 giây (`SIGSTOP`) rồi chạy tiếp |
| `lost` | Đứng hẳn, kết nối tới MySQL vẫn mở. Chạy thêm một lượt với `wait_timeout = 10` giây |

Trong `results/failover.txt`, "deal cuối cùng đổi sau T" là giờ ghi nhật ký trong transaction, còn "lô cuối commit sau T" của từng instance mới là giờ commit.

`results/failover-now-truncated.txt` là log của một bản lỗi: câu tìm việc dở dang lúc lên thay dùng `NOW()` không có phần dư, nên bỏ sót 83.500 deal. `results/handover.txt` là kết quả sau khi sửa.
