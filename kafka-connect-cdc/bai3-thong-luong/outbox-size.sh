#!/usr/bin/env bash
# Mot lan import 1000 san pham qua outbox: 1 event 1000 san pham vs 5 event 200 san pham,
# JSON vs protobuf, khong nen vs zstd. Chay tu thu muc kafka-connect-cdc, cum dang chay,
# da chay sql < bai3-thong-luong/sql/init.sql va build payload-gen:
#   bash bai3-thong-luong/outbox-size.sh
set -u
cd "$(dirname "$0")/.."
source lib.sh
export MSYS_NO_PATHCONV=1
# payload-gen chay trong image build tu Dockerfile: docker build -t payload-gen:1.0 bai3-thong-luong/payload-gen
NET=$(docker inspect -f '{{range $k,$v := .NetworkSettings.Networks}}{{$k}}{{end}}' "$(docker compose ps -q mysql)")
JDBC="jdbc:mysql://mysql:3306/shop?user=app&password=app&allowPublicKeyRetrieval=true&rewriteBatchedStatements=true"
C=bai3-thong-luong/connectors
K=/opt/kafka/bin

gen() { docker run --rm --network "$NET" payload-gen:1.0 "$@"; }
step() { echo; echo "=================== $* ==================="; }
disk() { docker compose exec -T kafka $K/kafka-log-dirs.sh --bootstrap-server kafka:9092 --describe --topic-list "$1" 2>/dev/null \
           | grep -o '"size":[0-9]*' | awk -F: -v t="$1" '{s += $2} END {printf "   %-28s %10d byte tren disk\n", t, s}'; }

# variant TEN PREFIX SERVER_ID FILE-GOC [them-tham-so]: tao cau hinh connector bien the
variant() {
  local name=$1 prefix=$2 sid=$3 base=$4 extra=${5:-}
  sed -e "s/\"database.server.id\": \"[0-9]*\"/\"database.server.id\": \"$sid\"/" \
      -e "s/\"topic.prefix\": \"[a-z]*\"/\"topic.prefix\": \"$prefix\"/" \
      -e "s/schema-history.[a-z]*\"/schema-history.$prefix\"/" \
      -e "s/\"transforms.outbox.route.topic.replacement\": \"[a-z]*\./\"transforms.outbox.route.topic.replacement\": \"$prefix./" \
      -e "s/\"snapshot.mode\": \"no_data\",/\"snapshot.mode\": \"no_data\", $extra/" \
      "$C/$base" > "/tmp/$name.json"
  put_config "$name" "/tmp/$name.json"
}

step "A. Mot event chua ca 1000 san pham, han muc mac dinh"
put_config outbox-json $C/outbox-json.json
put_config outbox-proto $C/outbox-proto.json
sleep 15
# Mot event nho truoc, de connector co offset dau tien (khong co offset thi no_data se bo qua event loi khi chay lai)
gen insert "$JDBC" json warmup 1 1
gen insert "$JDBC" proto warmup 1 1
sleep 8
gen insert "$JDBC" json import-a 1000 1000
gen insert "$JDBC" proto import-a 1000 1000
sleep 12
for c in outbox-json outbox-proto; do
  echo "-- $c:"; connect GET "/connectors/$c/status" | grep -oE '"state":"[A-Z]+"|The message is [0-9]+ bytes[^.]*' | sort -u
done

step "B. Nang han muc tam thoi cho outbox-json"
echo "-- B1. Chi nang max.request.size cua producer:"
variant outbox-json outjson 185001 outbox-json.json '"producer.override.max.request.size": "5242880",'
sleep 15
connect GET /connectors/outbox-json/status | grep -oE '"state":"[A-Z]+"|The request included a message larger[^.]*' | sort -u
echo "-- B2. Nang them max.message.bytes cua topic, restart task:"
docker compose exec -T kafka $K/kafka-configs.sh --bootstrap-server kafka:9092 --alter --entity-type topics \
  --entity-name outjson.product_request --add-config max.message.bytes=5242880
connect POST "/connectors/outbox-json/restart?includeTasks=true&onlyFailed=true" > /dev/null
sleep 15
connect GET /connectors/outbox-json/status | grep -oE '"state":"[A-Z]+"' | sort -u
offsets outjson.product_request
connect DELETE /connectors/outbox-json > /dev/null
connect DELETE /connectors/outbox-proto > /dev/null

step "C. Cat thanh 5 event x 200 san pham, han muc mac dinh; JSON/protobuf, khong nen/zstd"
variant j200 j200 185011 outbox-json.json
variant p200 p200 185012 outbox-proto.json
variant j200z j200z 185013 outbox-json.json '"producer.override.compression.type": "zstd",'
variant p200z p200z 185014 outbox-proto.json '"producer.override.compression.type": "zstd",'
sleep 20
gen insert "$JDBC" json import-c 1000 200
gen insert "$JDBC" proto import-c 1000 200
sleep 15
for c in j200 p200 j200z p200z; do
  echo "-- $c: $(connect GET "/connectors/$c/status" | grep -oE '"state":"[A-Z]+"' | sort -u | tr '\n' ' ')"
done
for t in j200.product_request p200.product_request j200z.product_request p200z.product_request; do
  offsets "$t"
done
echo "-- Dung luong tren disk (5 event moi topic):"
for t in j200.product_request j200z.product_request p200.product_request p200z.product_request; do disk "$t"; done
