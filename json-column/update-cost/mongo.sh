#!/usr/bin/env bash
# MongoDB 8.0, replica set 1 node: block doc tu dia khi doc 1 document theo _id (cache lanh), journal + oplog khi sua 1 truong nho.
cd "$(dirname "$0")"; export MSYS_NO_PATHCONV=1; C=loc-mongo
docker rm -f $C >/dev/null 2>&1
docker run -d --name $C --memory 600m mongo:8.0 --replSet rs0 --wiredTigerCacheSizeGB 0.25 >/dev/null
docker cp data $C:/lab >/dev/null
m(){ docker exec -i $C mongosh --quiet lab "$@"; }
until docker exec $C mongosh --quiet --eval 'db.runCommand({ping:1}).ok' >/dev/null 2>&1; do sleep 0.5; done
docker exec $C mongosh --quiet --eval 'rs.initiate({_id:"rs0",members:[{_id:0,host:"localhost:27017"}]}).ok; while(!db.hello().isWritablePrimary) sleep(200)' >/dev/null
for t in p4 p10 p100; do docker exec $C mongoimport --quiet -d lab -c $t --file /lab/$t.json; done
cat > /dev/null <<<''
docker exec -i $C bash -c 'cat > /tmp/w.js' <<'JS'
print('version', db.version());
for (const t of ['p4','p10','p100']) print(t, 'bson tb', Math.round(db[t].aggregate([{$group:{_id:null,s:{$avg:{$bsonSize:'$$ROOT'}}}}]).next().s));
const st=()=>{const w=db.serverStatus().wiredTiger; return {pay:Number(w.log['log bytes of payload data']), wr:Number(w.log['log bytes written']), mod:Number(w.cursor['cursor modify calls']), bw:Number(w['block-manager']['bytes written'])}};
const op=db.getSiblingDB('local').oplog.rs;
function run(t,label,f){ const n=200; db.adminCommand({fsync:1}); sleep(500);
  const ts0=op.find().sort({$natural:-1}).limit(1).next().ts; const a=st();
  for(let i=1;i<=n;i++) f(db[t],i); sleep(300); const b=st();
  db.adminCommand({fsync:1}); const c=st();
  const o=op.aggregate([{$match:{ts:{$gt:ts0},ns:'lab.'+t}},{$group:{_id:null,s:{$avg:{$bsonSize:'$$ROOT'}},n:{$sum:1}}}]).toArray()[0];
  print([t,label,'oplog/update',Math.round(o.s),'journal payload/update',Math.round((b.pay-a.pay)/n),'journal ghi/update',Math.round((b.wr-a.wr)/n),'modify/update',((b.mod-a.mod)/n).toFixed(2),'file du lieu/update (sau checkpoint)',Math.round((c.bw-a.bw)/n)].join(' | ')); }
for (const t of ['p4','p10','p100']) run(t,'$set views',(c,i)=>c.updateOne({_id:i},{$set:{views:NumberInt(2000+i)}}));
for (const t of ['p10','p100']) run(t,'$set status dai hon',(c,i)=>c.updateOne({_id:i},{$set:{status:'PROCESSING'}}));
for (const t of ['p10','p100']) run(t,'replaceOne ca document',(c,i)=>{const d=c.findOne({_id:i}); d.views=NumberInt(5000+i); c.replaceOne({_id:i},d)});
run('p10','200 lan $set views tren CUNG document',(c,i)=>c.updateOne({_id:700},{$set:{views:NumberInt(7000+i)}}));
JS
m /tmp/w.js
echo "== Doc 1 document theo _id, cache lanh: trung binh 10 id cach xa nhau"
for t in p4 p10 p100; do
  docker restart -t 20 $C >/dev/null
  until [ "$(docker exec $C mongosh --quiet --eval 'db.hello().isWritablePrimary' 2>/dev/null)" = true ]; do sleep 0.5; done
  m --eval "const s=()=>{const w=db.serverStatus().wiredTiger;return [Number(w['block-manager']['blocks read']),Number(w['block-manager']['bytes read']),Number(w.cache['pages read into cache'])]};
   db.$t.findOne({_id:1}); sleep(500); const a=s(); for(const i of [95,195,295,395,495,595,695,795,895,995]) db.$t.findOne({_id:i}); const b=s();
   print('$t','block/document',(b[0]-a[0])/10,'byte doc/document',Math.round((b[1]-a[1])/10),'page vao cache/document',(b[2]-a[2])/10, 'overflow pages', db.$t.stats().wiredTiger.btree['overflow pages'])"
done
docker rm -f $C >/dev/null
