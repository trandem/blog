#!/usr/bin/env bash
# Sinh cung mot bo document cho ba database: 1.000 san pham, ba co document (~4 KB, ~10 KB, ~100 KB van ban).
cd "$(dirname "$0")/data"
for spec in "4 42" "10 108" "100 1080"; do
  set -- $spec
  awk -v s="$1" -v n="$2" 'BEGIN{
    srand(42+s); h="0123456789abcdef";
    for(i=1;i<=1000;i++){
      d="\"sku\":\"SKU-" i "\",\"status\":\"NEW\",\"views\":1000,\"attrs\":[";
      for(j=1;j<=n;j++){ v=""; for(k=0;k<32;k++) v=v substr(h,int(rand()*16)+1,1);
        d=d (j>1?",":"") "{\"code\":\"attr_" j "\",\"label\":\"Thuoc tinh " j "\",\"value\":\"" v "\"}" }
      d=d "]";
      print i "\t{" d "}" > ("p" s ".tsv");
      print "{\"_id\":" i "," d "}" > ("p" s ".json");
    }}'
done
wc -c p*.tsv
