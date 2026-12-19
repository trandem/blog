#!/usr/bin/env bash
# Do chi phi them, huy, lay lich cua tung cau truc. Khoang 12 phut. Ket qua: results/jmh.txt
cd "$(dirname "$0")"
run() { docker compose exec -T bench java -cp target/lab.jar org.openjdk.jmh.Main "$@"; }
{
  run 'StructureBench.add$'
  run 'StructureBench.cancelMany$' -p kind=TreeMapBuckets,HashedWheel,HierarchicalWheel
  run 'StructureBench.cancelFew$' -p kind=PriorityQueue
  run 'StructureBench.drain$'
  run 'StructureBench.(add|cancelMany)$' -p kind=TreeMapBuckets -p times=hours -p size=2000000
} | tee results/jmh-full.txt | grep -E '^(Benchmark|StructureBench)' | tee results/jmh.txt
