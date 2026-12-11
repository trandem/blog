#!/usr/bin/env bash
# Thu bon cua kiem tra kich thuoc bang mot message JSON 1000 san pham (khoang 2,5 MB).
# Chay tu thu muc kafka-connect-cdc sau khi cum da chay va payload-gen da build:
#   bash bai3-thong-luong/size-limits.sh
set -u
cd "$(dirname "$0")/.."
source lib.sh
export MSYS_NO_PATHCONV=1
# payload-gen chay trong image build tu Dockerfile: docker build -t payload-gen:1.0 bai3-thong-luong/payload-gen
K=/opt/kafka/bin

payload() { docker run --rm payload-gen:1.0 json 1000; }

kafka() { docker compose exec -T kafka "$@"; }

# produce TOPIC [producer-property ...]: gui 1 message, in loi neu co
produce() {
  local t=$1; shift
  local args=()
  # "zstd" dung co --compression-codec: console producer ghi de compression.type bang co nay
  for p in "$@"; do
    if [ "$p" = zstd ]; then args+=(--compression-codec zstd); else args+=(--producer-property "$p"); fi
  done
  payload | kafka $K/kafka-console-producer.sh --bootstrap-server kafka:9092 --topic "$t" "${args[@]}" 2>&1 \
    | grep -oE "(RecordTooLargeException|The message is [0-9]+ bytes[^.]*|The request included a message larger[^.]*)" | sort -u
  echo "   -> so message tren $t: $(kafka $K/kafka-get-offsets.sh --bootstrap-server kafka:9092 --topic "$t" | awk -F: '{s+=$3} END {print s}')"
}

payload | wc -c | awk '{print "Kich thuoc message: " $1 " byte"}'

kafka $K/kafka-topics.sh --bootstrap-server kafka:9092 --create --topic size-default --partitions 1 > /dev/null 2>&1
kafka $K/kafka-topics.sh --bootstrap-server kafka:9092 --create --topic size-big --partitions 1 \
  --config max.message.bytes=5242880 > /dev/null 2>&1

echo; echo "1. Producer mac dinh (max.request.size = 1048576), khong nen"
produce size-default

echo; echo "2. Bat nen zstd, giu max.request.size mac dinh"
produce size-default zstd

echo; echo "3. max.request.size = 5 MB, khong nen, topic mac dinh (broker message.max.bytes ~ 1 MB)"
produce size-default max.request.size=5242880

echo; echo "4. max.request.size = 5 MB, nen zstd, topic mac dinh"
produce size-default max.request.size=5242880 zstd

echo; echo "5. max.request.size = 5 MB, khong nen, topic max.message.bytes = 5 MB"
produce size-big max.request.size=5242880

echo; echo "6. Consumer mac dinh (max.partition.fetch.bytes = 1048576) doc message 2,5 MB tren size-big"
kafka $K/kafka-console-consumer.sh --bootstrap-server kafka:9092 --topic size-big --from-beginning \
  --max-messages 1 --timeout-ms 15000 2>/dev/null | wc -c | awk '{print "   -> doc duoc " $1 " byte"}'

echo; echo "Dung luong tren disk cua hai topic (sau nen neu co):"
kafka $K/kafka-log-dirs.sh --bootstrap-server kafka:9092 --describe --topic-list size-default,size-big 2>/dev/null \
  | grep -o '"partition":"[^"]*","size":[0-9]*'
