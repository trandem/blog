#!/usr/bin/env bash
# Chay trong container. Doc kich ban nhieu session tu stdin:
#   A> cau lenh        gui cau lenh cho session A (moi chu cai la mot session psql rieng)
#   @sleep 1.5         nghi
#   # ghi chu          in ra de doc ket qua
# Cac buoc cach nhau STEP giay, nen thu tu dong trong ket qua la thu tu thoi gian.
STEP=${STEP:-0.4}
DIR=$(mktemp -d)
declare -A FD
open_session() {
  local s=$1 fd
  mkfifo "$DIR/$s"
  ( psql -X -a -U demo -d demo -v PROMPT1= < "$DIR/$s" 2>&1 | sed -u -e "s/^/[$s] /" -e 's/ *$//' ) &
  exec {fd}> "$DIR/$s"
  FD[$s]=$fd
  printf '%s\n' "SET application_name = 'session_$s';" '\timing on' >&"$fd"
  sleep 0.3
}
while IFS= read -r line; do
  case $line in
    '@sleep '*) sleep "${line#@sleep }" ;;
    [A-Z]'> '*)
      s=${line:0:1}
      [[ -n ${FD[$s]} ]] || open_session "$s"
      printf '%s\n' "${line:3}" >&"${FD[$s]}"
      sleep "$STEP" ;;
    *) echo "$line" ;;
  esac
done
for s in "${!FD[@]}"; do fd=${FD[$s]}; exec {fd}>&-; done
wait
rm -rf "$DIR"
