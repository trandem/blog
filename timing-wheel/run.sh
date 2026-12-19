#!/usr/bin/env bash
# Cach chay: xem README.md. Ket qua ghi vao results/.
cd "$(dirname "$0")"
lab() { docker compose exec -T bench java -Dstdout.encoding=UTF-8 -Dfile.encoding=UTF-8 "$@"; }
timers() {
  # cost chay 3 luot vi GC lam so do dao dong, lay trung vi
  for scenario in cost cost cost threads startup cdc cpu freeze burst idle backlog memory far; do
    for kind in own netty jdk; do lab -Xmx2g -cp target/lab.jar lab.TimerChecks $kind $scenario; done
  done
  for kind in own netty jdk; do
    docker compose exec -T bench-1cpu java -Dstdout.encoding=UTF-8 -Xmx1g -cp target/lab.jar lab.TimerChecks $kind cpu
  done
  lab -Xmx2g -cp target/lab.jar lab.TimerChecks own cancel
  lab -Xmx2g -cp target/lab.jar lab.TimerChecks own race
}
# Loi chay hai lan va chay som tron mot vong khong gap o moi luot, nen phai nap lai nhieu lan
repeat() {
  for round in $(seq ${ROUNDS:-12}); do
    for kind in own netty jdk; do lab -Xmx2g -cp target/lab.jar lab.TimerChecks $kind startup; done
  done
}
deals() {
  lab -Xmx1g -cp target/lab.jar lab.DealBench scan
  for round in 1 2 3; do
    for cfg in "poll 4 500 100" "poll 16 500 100" "dispatch 16 500 100" "memory 16 500" "memory 16 32" "memory 16 1" "dispatch 1 500 100" "memory 1 500" "naive 3000"; do
      lab -Xmx1g -cp target/lab.jar lab.DealBench $cfg
    done
  done
}
# Thoi gian cua tung cau SQL trong luc 100.000 deal cung den gio
digest() {
  local sql="SELECT LEFT(digest_text, 60) cau, count_star so_lan, ROUND(avg_timer_wait / 1e9, 1) trung_binh_ms, sum_rows_affected dong_sua
    FROM performance_schema.events_statements_summary_by_digest
    WHERE schema_name = 'demo' AND (digest_text LIKE '%SKIP LOCKED%' OR digest_text LIKE 'UPDATE%WHERE%id% IN %')
    ORDER BY sum_timer_wait DESC LIMIT 3"
  for cfg in "poll 4 500 100" "poll 16 500 100" "dispatch 16 500 100" "memory 16 500"; do
    docker compose exec -T mysql mysql -uroot -pdemo -e 'TRUNCATE performance_schema.events_statements_summary_by_digest' 2>/dev/null
    lab -Xmx1g -cp target/lab.jar lab.DealBench $cfg | tail -1
    docker compose exec -T mysql mysql -uroot -pdemo -t -e "$sql" 2>/dev/null
  done
}
# Mot luot quet khi chua co deal nao toi gio, tren du lieu nam rai rac: may dev, roi gia lap disk cham
scanbench() { lab -cp target/lab.jar lab.ScanBench deals_mixed products_wide "$@"; }
visible() { docker compose exec -T mysql mysql -uroot -pdemo demo -e "ALTER TABLE deals_mixed ALTER INDEX idx_status_start $1, ALTER INDEX idx_status_end $1, ALTER INDEX idx_status_product $1" 2>/dev/null; }
scan() {
  local slow="-f docker-compose.yml -f docker-compose.slow-disk.yml"
  echo "== may dev: bo nho dem 1 GB"
  visible INVISIBLE; echo "chi co index (status):"; scanbench or 4
  visible VISIBLE; echo "du index:"; for what in or each sequential parallel; do scanbench $what 8; done
  echo "== disk cham: bo nho dem 256 MB, 3.000 luot doc moi giay"
  docker compose $slow up -d --wait mysql > /dev/null 2>&1
  visible INVISIBLE; echo "chi co index (status):"; scanbench or 3
  visible VISIBLE; echo "du index:"; for what in or each sequential parallel; do scanbench $what 4; done
}
# Bon cau quet chay song song, moi cau mot nhip. Chay sau "scan", luc MySQL dang o che do disk cham
loops() {
  for ms in 1000 1000 1000 100 100 100; do
    docker compose exec -T mysql mysql -uroot -pdemo -N -e "SELECT CONCAT('KILL ', id, ';') FROM information_schema.processlist WHERE command = 'Query' AND info LIKE '%deals_mixed%' AND info NOT LIKE '%processlist%'" 2>/dev/null | docker compose exec -T mysql mysql -uroot -pdemo 2>/dev/null
    lab -Ddeals=deals_mixed -Dproducts=products_wide -cp target/lab.jar lab.ScanLoops $ms 300
  done
}
# Bang tra products: chi khoa chinh, them (id, price) de MySQL tu chon, hay ep dung (id, price). Chay sau "pricedata"
index_price() { docker compose exec -T mysql mysql -uroot -pdemo demo -e "ALTER TABLE products_wide $1" 2>&1 | grep -i error; }
plan() { docker compose exec -T mysql mysql -uroot -pdemo -t demo -e "EXPLAIN SELECT d.id FROM deals_mixed d JOIN products_wide p $1 ON p.id = d.product_id WHERE d.status = 'running' AND d.deal_price <> p.price" 2>/dev/null; }
# Tat han MySQL (cho ghi xong xuong disk) roi bat lai, de moi phep do bat dau voi bo nho dem trong
restart() {
  docker compose stop -t 300 mysql > /dev/null 2>&1
  docker compose $files up -d mysql > /dev/null 2>&1
  until docker compose exec -T mysql mysql -h 127.0.0.1 -uroot -pdemo -e "SELECT 1" > /dev/null 2>&1; do sleep 2; done
}
lookup() {
  local files rounds mode
  for mode in fast slow; do
    if [ $mode = fast ]; then files="-f docker-compose.yml"; rounds=6; echo "== may dev"
    else files="-f docker-compose.yml -f docker-compose.slow-disk.yml"; rounds=4; echo "== disk cham: bo nho dem 256 MB, 3.000 luot doc moi giay"; fi
    restart; scanbench price $rounds
    index_price "ADD KEY idx_id_price (id, price)"; restart; plan; plan "FORCE INDEX (idx_id_price)"
    scanbench price $rounds; restart; scanbench price $rounds idx_id_price
    index_price "DROP KEY idx_id_price"
  done
}
# Cot price nam trong index thi moi lan doi gia phai sua them index. Do xen ke vi thoi gian ghi dao dong nhieu
reprice() {
  local files="-f docker-compose.yml" i
  restart; scanbench reprice 2 > /dev/null
  for i in 1 2 3 4 5; do
    echo "chi co khoa chinh:"; scanbench reprice 4
    index_price "ADD KEY idx_id_price (id, price)"
    echo "co them (id, price):"; scanbench reprice 4
    index_price "DROP KEY idx_id_price"
  done
}
# ---------- Bai 2 ----------
peak() {
  for round in 1 2 3; do
    # worker, connection, lo, ms cho service san pham, so thread tinh toan chay chung process
    for cfg in "16 16 32 0" "16 16 32 50" "16 16 32 200" "64 16 32 200" "128 16 32 200" "16 16 500 200" "64 16 500 200" \
               "4 4 500 0" "8 8 500 0" "16 16 500 0" "32 32 500 0" "64 64 500 0" "16 16 500 0 20"; do
      lab -Xmx1g -cp target/lab.jar lab.PeakBench peak $cfg
    done
  done
}
small() {
  for round in 1 2 3; do
    for cfg in "trickle 2000 direct" "trickle 2000 gather" "overlap ticket" "overlap recompute" \
               "poison forever 1" "poison forever 20" "poison split 20" "reread no" "reread yes" "early drop" "early again"; do
      lab -Xmx1g -cp target/lab.jar lab.PeakBench $cfg
    done
  done
  lab -Xmx1g -cp target/lab.jar lab.PeakBench queries
  # Muon connection truoc roi moi goi service: 64 worker cung khong nhanh hon 16
  lab -Xmx1g -DborrowFirst=true -cp target/lab.jar lab.PeakBench peak 64 16 32 200
  # Container gioi han 1 CPU
  docker compose up -d --no-deps bench-1cpu > /dev/null 2>&1
  for cfg in "16 16 500 0" "16 16 32 0" "16 16 500 0 4" "16 16 500 0 4" "16 16 500 0 4"; do
    docker compose exec -T bench-1cpu java -Dstdout.encoding=UTF-8 -Xmx700m -cp target/lab.jar lab.PeakBench peak $cfg
  done
  docker compose stop bench-1cpu > /dev/null 2>&1
}
instance() { echo "java -Dstdout.encoding=UTF-8 -Xmx700m -Dlive=$1 $SESSION -cp target/lab.jar lab.Instance"; }
# Hai instance cung nap lich, A la leader va gap su co 0,7 giay sau khi 100.000 deal toi gio
failover() {
  local live=25000 t
  if [ "$1" = lost ]; then live=65000; fi
  t=$(lab -cp target/lab.jar lab.Instance prepare 30 | tail -1)
  if [ "$1" = restart ]; then    # chi co mot instance, chet thi bat lai ngay
    docker compose exec -T bench bash -c "$(instance $live) run A 5000 $t kill 700; $(instance $live) run A 5000 $t"
  else
    docker compose exec -T bench bash -c "$(instance $live) run A 5000 $t $1 700 & sleep 7; $(instance $live) run B 5000 $t; if [ $1 = lost ]; then kill -9 %1; fi; wait"
  fi
  lab -cp target/lab.jar lab.Instance report $t
}
failovers() {
  for round in 1 2 3; do
    for incident in none term kill restart stop lost; do echo "== $incident"; failover $incident; done
    echo "== lost, wait_timeout = 10 giay"; SESSION="-Dsession=wait_timeout=10" failover lost
  done
}
# Doi leader ngay quanh 0h, tu 0,9 giay truoc toi 0,1 giay sau
handover() {
  local t
  for ms in -900 -700 -500 -300 -100 0 100; do
    echo "== tat em o T $ms ms"
    t=$(lab -cp target/lab.jar lab.Instance prepare 20 | tail -1)
    docker compose exec -T bench bash -c "$(instance 10000) run A 5000 $t term $ms & sleep 7; $(instance 10000) run B 5000 $t; wait"
    lab -cp target/lab.jar lab.Instance report $t
  done
}
# Vua nap 1 trieu deal vua co nguoi sua, so lich trong bo nho voi database. Can Kafka va Debezium
gap() {
  docker compose exec -T mysql mysql -uroot -pdemo -e "SET GLOBAL innodb_buffer_pool_size = 536870912" 2>/dev/null    # nhuong bo nho cho Kafka
  docker compose up -d --wait kafka connect > /dev/null 2>&1
  docker compose exec -T connect curl -s -X PUT -H "Content-Type: application/json" --data @- http://localhost:8083/connectors/deals/config < sql/connector.json > /dev/null
  sleep 20
  # Event dau tien tao ra topic
  docker compose exec -T mysql mysql -uroot -pdemo demo -e "UPDATE deals SET updated_at = NOW() + INTERVAL 1 SECOND WHERE id BETWEEN 4200001 AND 4200100" 2>/dev/null
  sleep 10
  for round in 1 2 3; do
    for strategy in latest idpatch seek; do lab -Xmx600m -cp target/lab.jar lab.StartupGap $strategy 100; done
  done
  docker compose rm -sf kafka connect > /dev/null 2>&1
  docker compose exec -T mysql mysql -uroot -pdemo -e "SET GLOBAL innodb_buffer_pool_size = 1073741824" 2>/dev/null
}
case "$1" in
  load)   docker compose exec -T mysql mysql -uroot -pdemo demo < sql/load.sql 2>/dev/null ;;
  timers) timers | tee results/timers.txt ;;
  repeat) repeat | tee results/startup-repeat.txt ;;
  naive)  lab -Xmx1g -cp target/lab.jar lab.DealBench naive 100000 | tee results/deals-naive-full.txt ;;
  schedule) lab -Xmx2g -cp target/lab.jar lab.DealScheduleCheck | tee results/deal-schedule.txt ;;
  redis)  lab -Xmx1g -cp target/lab.jar lab.RedisZset | tee results/redis.txt ;;
  deals)  deals | tee results/deals.txt ;;
  mixed)  docker compose exec -T mysql mysql -uroot -pdemo demo < sql/scan-mixed.sql 2>/dev/null ;;
  scan)   scan 2>&1 | tee results/scan-mixed.txt ;;
  loops)  loops 2>&1 | tee results/scan-loops.txt ;;
  pricedata) docker compose exec -T mysql mysql -uroot -pdemo demo < sql/price-lookup.sql 2>/dev/null ;;
  lookup) lookup 2>&1 | tee results/price-lookup.txt ;;
  reprice) reprice 2>&1 | tee results/price-update.txt ;;
  digest) digest | tee results/digest.txt ;;
  load2)  docker compose exec -T mysql mysql -uroot -pdemo demo < sql/part2.sql 2>/dev/null ;;
  late)   lab -cp target/lab.jar lab.LateStartCheck | tee results/late-start.txt ;;
  peak)   peak | tee results/peak.txt ;;
  small)  small | tee results/peak-small.txt ;;
  failover) failovers 2>&1 | tee results/failover.txt ;;
  handover) handover 2>&1 | tee results/handover.txt ;;
  gap)    gap 2>&1 | tee results/startup-gap.txt ;;
  *) echo "bai 1: bash run.sh load | deals | digest | mixed | scan | loops | pricedata | lookup | reprice | naive | redis | timers | repeat | schedule"
     echo "bai 2: bash run.sh load2 | late | peak | small | failover | handover | gap"; exit 1 ;;
esac
