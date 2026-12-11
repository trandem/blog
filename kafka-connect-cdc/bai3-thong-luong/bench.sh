#!/usr/bin/env bash
# Do thong luong cua source connector voi cac bo cau hinh producer khac nhau.
# Chay tu thu muc kafka-connect-cdc, sau khi da: docker compose up -d --wait
#   va: source lib.sh; sql < bai3-thong-luong/sql/init.sql
#
#   bash bai3-thong-luong/bench.sh DELAY_MS SO_LUOT
#
# DELAY_MS: do tre them vao moi goi tin Kafka gui ra (tc netem), gia lap mang giua Connect va Kafka.
# Moi luot: tao connector moi (snapshot.mode=no_data), STOP, UPDATE 100.000 dong (100.000 ban ghi binlog),
# RESUME, cho du 100.000 message, roi tinh thong luong tu LogAppendTime cua message dau va cuoi.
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

# Do tre mang: tc netem trong network namespace cua container kafka
docker run --rm --net "container:$KAFKA" --cap-add NET_ADMIN alpine:3.20 sh -c \
  "apk add -q --no-cache iproute2-tc > /dev/null && (tc qdisc del dev eth0 root 2> /dev/null; true) && \
   if [ $DELAY -gt 0 ]; then tc qdisc add dev eth0 root netem delay ${DELAY}ms; fi && tc qdisc show dev eth0"

# Ba bo cau hinh producer, ghi de bang producer.override.* tren tung connector
# So partition cua topic du lieu: 1 voi bien the default-p1, con lai 6
partitions() { if [ "$1" = default-p1 ]; then echo 1; else echo 6; fi; }

# SOCKBUF=1: producer khong dat co dinh bo dem socket gui (send.buffer.bytes=-1), cho thi nghiem socket buffer
sockbuf_config() { if [ "${SOCKBUF:-0}" = 1 ]; then echo '"producer.override.send.buffer.bytes": "-1",'; fi; }

variant_config() {
  case "$1" in
    default|default-p1) echo "" ;;
    inflight5) echo '"producer.override.enable.idempotence": "true", "producer.override.max.in.flight.requests.per.connection": "5",' ;;
    batch256k) echo '"producer.override.batch.size": "262144", "producer.override.linger.ms": "20",' ;;
    both)      echo '"producer.override.enable.idempotence": "true", "producer.override.max.in.flight.requests.per.connection": "5", "producer.override.batch.size": "262144", "producer.override.linger.ms": "20",' ;;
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
  local name="bench-$variant-$run-$STAMP" prefix="b${STAMP}x${id}"
  local topic="$prefix.shop.bench"
  local file
  # Tao truoc topic du lieu va cho co leader. Topic do producer tu tao giua chung (vd topic doi schema)
  # tung lam producer idempotent ket o vong OUT_OF_ORDER_SEQUENCE_NUMBER trong mot luot do.
  docker compose exec -T kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server kafka:9092 --create \
    --topic "$topic" --partitions "$(partitions "$variant")" --config message.timestamp.type=LogAppendTime > /dev/null
  # Topic doi schema (ten = topic.prefix): connector ghi vao day luc khoi dong, nho vay co offset dau tien.
  # Khong co offset thi no_data sau STOP/RESUME bat dau tu vi tri hien tai va bo qua du lieu don san.
  docker compose exec -T kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server kafka:9092 --create \
    --topic "$prefix" --partitions 1 > /dev/null
  sleep 3
  file=$(mktemp)
  cat > "$file" <<EOF
{
  "connector.class": "io.debezium.connector.mysql.MySqlConnector",
  "tasks.max": "1",
  "database.hostname": "mysql", "database.port": "3306",
  "database.user": "debezium", "database.password": "dbz",
  "database.server.id": "$((186000 + id))",
  "topic.prefix": "$prefix",
  "database.include.list": "shop",
  "table.include.list": "shop.bench",
  "schema.history.internal.kafka.bootstrap.servers": "kafka:9092",
  "schema.history.internal.kafka.topic": "schema-history.$prefix",
  "snapshot.mode": "no_data",
  $(variant_config "$variant")
  $(sockbuf_config)
  "include.schema.changes": "true"
}
EOF
  put_config "$name" "$file" > /dev/null
  rm -f "$file"
  sleep 12
  wait_state "$name" stop STOPPED
  sql -e "UPDATE shop.bench SET stock = stock + 1;"
  wait_state "$name" resume RUNNING
  local t0=$(date +%s)
  local total=0 waited=0
  while [ "$total" -lt "$N" ] && [ "$waited" -lt 300 ]; do
    sleep 3; waited=$((waited + 3))
    total=$(offsets "$topic" 2>/dev/null | awk -F: '{s += $3} END {print s + 0}')
  done
  echo "   $variant run $run: $total message sau $(($(date +%s) - t0)) giay, OUT_OF_ORDER_SEQUENCE_NUMBER: $(docker compose logs --no-log-prefix connect 2>/dev/null | grep "connector-producer-$name-0" | grep -c OUT_OF_ORDER_SEQUENCE)" >&2
  # Thoi diem broker ghi nhan message dau va cuoi (LogAppendTime), tinh tren moi partition
  docker compose exec -T kafka /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server kafka:9092 \
    --topic "$topic" --from-beginning --timeout-ms 8000 \
    --formatter-property print.timestamp=true --formatter-property print.value=false 2>/dev/null \
  | awk -F'[:\t ]' -v v="$variant" -v r="$run" -v d="$DELAY" '
      /LogAppendTime/ { t = $2 + 0; n++; if (min == 0 || t < min) min = t; if (t > max) max = t }
      END { ms = max - min; printf "delay=%sms sockbuf='"${SOCKBUF:-0}"' variant=%-9s run=%s messages=%d span_ms=%d msg_per_s=%d\n", d, v, r, n, ms, (ms > 0 ? n * 1000 / ms : 0) }'
  connect DELETE "/connectors/$name" > /dev/null
  docker compose exec -T kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server kafka:9092 \
    --delete --topic "$topic" > /dev/null 2>&1
}

id=$((DELAY * 100))
for run in $(seq 1 "$RUNS"); do
  for variant in ${VARIANTS:-default-p1 default inflight5 batch256k both}; do
    id=$((id + 1))
    run_one "$variant" "$run" "$id"
  done
done

# Go do tre
docker run --rm --net "container:$KAFKA" --cap-add NET_ADMIN alpine:3.20 sh -c \
  "apk add -q --no-cache iproute2-tc > /dev/null && (tc qdisc del dev eth0 root 2> /dev/null; true)"
