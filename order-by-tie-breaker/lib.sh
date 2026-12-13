my() { docker compose exec -T mysql mysql -uroot -pdemo demo -N "$@" 2>/dev/null; }
pg() { docker compose exec -T postgres psql -U demo -d demo -XqAt -F $'\t' "$@"; }
# sinh cau lat trang: pages <so trang> <size> <menh de sau FROM orders>
pages() { for ((p=0; p<$1; p++)); do echo "SELECT $p, id FROM (SELECT * FROM orders $3 LIMIT $2 OFFSET $((p*$2))) x;"; done; }
raw()   { for ((p=0; p<$1; p++)); do echo "SELECT * FROM orders $3 LIMIT $2 OFFSET $((p*$2));"; done; }
# dem: tong dong nhan ve, so don phan biet, so don trung giua trang 1 va trang 2
tally() { awk -v size="$1" '{n++; k=$1; if(!(k in s)) d++; s[k]++; if(n<=size) a[k]=1; else if(n<=2*size && (k in a)) t++}
  END{printf "nhan ve %d, phan biet %d, sot %d, trang 2 lap trang 1: %d\n", n, d, n-d, t+0}'; }
