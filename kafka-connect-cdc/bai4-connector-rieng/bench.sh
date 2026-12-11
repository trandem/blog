#!/usr/bin/env bash
# Do thong luong cua minicdc voi 1 producer va N producer. Chay tu thu muc kafka-connect-cdc sau khi:
#   docker compose -f docker-compose.yml -f bai4-connector-rieng/compose.yml up -d --build --wait
#   source lib.sh; sql < bai3-thong-luong/sql/init.sql
#
#   bash bai4-connector-rieng/bench.sh DELAY_MS SO_LUOT
#
# Moi luot: tao topic 6 partition (LogAppendTime), tao connector, ghi 1 transaction nho vao bang khac
# de connector co offset dau tien, STOP, UPDATE 100.000 dong cua shop.bench, RESUME, do nhu bai 3.
set -u
cd "$(dirname "$0")/.."
source lib.sh
DELAY=${1:-0}
RUNS=${2:-3}
N=100000
KAFKA=$(docker compose ps -q kafka)
# Ten connector va topic rieng cho moi lan chay: Connect giu offset theo TEN connector ke ca sau khi xoa,
# dung lai ten cu thi connector doc tiep tu offset cua lan chay truoc.
STAMP=$(date +%H%M%S)
K=/opt/kafka/bin

docker run --rm --net "container:$KAFKA" --cap-add NET_ADMIN alpine:3.20 sh -c \
  "apk add -q --no-cache iproute2-tc > /dev/null && (tc qdisc del dev eth0 root 2> /dev/null; true) && \
   if [ $DELAY -gt 0 ]; then tc qdisc add dev eth0 root netem delay ${DELAY}ms; fi && tc qdisc show dev eth0"

sql -e "CREATE TABLE IF NOT EXISTS shop.warmup (id INT PRIMARY KEY, n INT); INSERT IGNORE INTO shop.warmup VALUES (1, 0);"

variant_config() {
  case "$1" in
    p1-inflight1) echo '"producer.count": "1", "producer.enable.idempotence": "false", "producer.max.in.flight.requests.per.connection": "1",' ;;
    p4-inflight1) echo '"producer.count": "4", "producer.enable.idempotence": "false", "producer.max.in.flight.requests.per.connection": "1",' ;;
    p1-inflight5) echo '"producer.count": "1", "producer.enable.idempotence": "true", "producer.max.in.flight.requests.per.connection": "5",' ;;
  esac
}

# wait_state TEN stop|resume TRANG-THAI: goi lenh, kiem tra trang thai connector, thu lai neu chua dung
wait_state() {
  local name=$1 action=$2 want=$3 i
  for i in 1 2 3 4 5 6 7 8 9 10; do
    connect PUT "/connectors/$name/$action" > /dev/null
    sleep 3
    if connect GET "/connectors/$name/status" | grep -q "\"connector\":{\"state\":\"$want\""; then return 0; fi
  done
  echo "   khong dua duoc $name ve $want" >&2
}

run_one() {
  local variant=$1 run=$2 id=$3
  local name="mini-$variant-$run-$STAMP" topic="mini${STAMP}x$id.shop.bench" file
  docker compose exec -T kafka $K/kafka-topics.sh --bootstrap-server kafka:9092 --create --topic "$topic" \
    --partitions 6 --config message.timestamp.type=LogAppendTime > /dev/null
  file=$(mktemp)
  cat > "$file" <<EOF
{
  "connector.class": "lab.bai4.MiniCdcSourceConnector",
  "tasks.max": "1",
  "mysql.host": "mysql", "mysql.port": "3306",
  "mysql.user": "debezium", "mysql.password": "dbz",
  "mysql.server.id": "$((187000 + id))",
  "table": "shop.bench",
  "topic": "$topic",
  $(variant_config "$variant")
  "producer.bootstrap.servers": "kafka:9092",
  "producer.acks": "all"
}
EOF
  put_config "$name" "$file" > /dev/null
  rm -f "$file"
  sleep 8
  sql -e "UPDATE shop.warmup SET n = n + 1 WHERE id = 1;"
  sleep 8
  wait_state "$name" stop STOPPED
  sql -e "UPDATE shop.bench SET stock = stock + 1;"
  wait_state "$name" resume RUNNING
  local t0=$(date +%s)
  local total=0 waited=0
  while [ "$total" -lt "$N" ] && [ "$waited" -lt 600 ]; do
    sleep 3; waited=$((waited + 3))
    total=$(offsets "$topic" 2>/dev/null | awk -F: '{s += $3} END {print s + 0}')
  done
  echo "   $variant run $run: $total message sau $(($(date +%s) - t0)) giay" >&2
  docker compose exec -T kafka $K/kafka-console-consumer.sh --bootstrap-server kafka:9092 \
    --topic "$topic" --from-beginning --timeout-ms 8000 \
    --formatter-property print.timestamp=true --formatter-property print.value=false 2>/dev/null \
  | awk -F'[:\t ]' -v v="$variant" -v r="$run" -v d="$DELAY" '
      /LogAppendTime/ { t = $2 + 0; n++; if (min == 0 || t < min) min = t; if (t > max) max = t }
      END { ms = max - min; printf "delay=%sms variant=%-12s run=%s messages=%d span_ms=%d msg_per_s=%d\n", d, v, r, n, ms, (ms > 0 ? n * 1000 / ms : 0) }'
  connect DELETE "/connectors/$name" > /dev/null
  docker compose exec -T kafka $K/kafka-topics.sh --bootstrap-server kafka:9092 --delete --topic "$topic" > /dev/null 2>&1
}

id=$((DELAY * 100))
for run in $(seq 1 "$RUNS"); do
  for variant in p1-inflight1 p4-inflight1 p1-inflight5; do
    id=$((id + 1))
    run_one "$variant" "$run" "$id"
  done
done

docker run --rm --net "container:$KAFKA" --cap-add NET_ADMIN alpine:3.20 sh -c \
  "apk add -q --no-cache iproute2-tc > /dev/null && (tc qdisc del dev eth0 root 2> /dev/null; true)"
