// Hai loai index cua MongoDB nhac trong bai: compound multikey (loc tag + sap thoi gian) va wildcard.
db.p.drop(); const b=[]; for(let i=1;i<=100000;i++){ b.push({_id:i, tags:[i%20, 20+i%37, 100+i%1000], created_at:new Date(1767225600000+i*60000), attributes:{brand:['Samsung','Apple','Xiaomi','Oppo'][i%4], ram:[4,6,8,12][(i>>2)%4], pin:3000+i%3000}}); if(b.length==5000){db.p.insertMany(b); b.length=0;} }
db.p.createIndex({tags:1,created_at:-1}); db.p.createIndex({'attributes.$**':1});
const plan=s=>{const r=[]; for(let x=s;x;x=x.inputStage) r.push(x.stage); return r.join(' <- ')};
const show=(l,c)=>{const e=c.explain('executionStats'); print(l,'|',plan(e.executionStats.executionStages),'| tra ve',e.executionStats.nReturned,'| key quet',e.executionStats.totalKeysExamined,'| document doc',e.executionStats.totalDocsExamined)};
show('tag=7, 20 san pham moi nhat', db.p.find({tags:7}).sort({created_at:-1}).limit(20));
show('wildcard: pin >= 5990', db.p.find({'attributes.pin':{$gte:5990}}));
show('wildcard: pin >= 5990 va brand', db.p.find({'attributes.pin':{$gte:5990},'attributes.brand':'Apple'}));
