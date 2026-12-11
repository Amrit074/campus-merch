import assert from 'node:assert/strict';
import {performance} from 'node:perf_hooks';

const origin=process.env.CAMPUS_TEST_URL || 'http://localhost:8091';
const clients={};
async function request(path,{as,body,expected=200}={}) {
  const state=clients[as];
  const headers=state?{Cookie:state.cookie,'X-CSRF':state.csrf}:{};
  if(body!==undefined&&!(body instanceof FormData))headers['Content-Type']='application/json';
  const response=await fetch(origin+'/api'+path,{headers,method:body===undefined?'GET':'POST',body:body instanceof FormData?body:body===undefined?undefined:JSON.stringify(body)});
  const raw=await response.text();
  assert.equal(response.status,expected,`${path}: ${raw}`);
  return {data:raw&&response.headers.get('content-type')?.includes('json')?JSON.parse(raw):raw,response};
}
for(const as of ['student','external','seller','coordinator','finance']) {
  const {data,response}=await request('/login',{body:{email:as+'@demo.campus',password:'CampusDemo!26'}});
  clients[as]={csrf:data.csrf,cookie:response.headers.get('set-cookie').split(';')[0]};
}
async function post(as,path,body,expected){return (await request(path,{as,body,expected})).data}
const store=(await request('/store/circuit')).data;
assert.equal(store.offers.find(o=>o.id==='combo').price,114900);
const proposal=new FormData(); for(const [k,v] of Object.entries({event:'circuit',title:'Competition merch',kind:'OFFICIAL',details:'Two approved apparel designs.'}))proposal.set(k,v);
const created=await post('student','/proposals',proposal);
await post('external','/proposals/'+created.id+'/decision',{approve:true},403);
await post('coordinator','/proposals/'+created.id+'/decision',{approve:true});
const newCollection=await post('coordinator','/proposals/'+created.id+'/seller',{seller:'seller'});
await post('seller','/collections/'+newCollection.id+'/publish',{},409);
await post('seller','/collections/'+newCollection.id+'/offers',{art:'shirt',title:'Competition Tee',description:'Official cotton tee.',price:39900});
const profile=new FormData(); for(const [k,v] of Object.entries({method:'UPI',payee:'Demo Committee',destination:'committee@demo'}))profile.set(k,v);
await post('seller','/collections/'+newCollection.id+'/profiles',profile);
const finance=(await request('/workspace',{as:'finance'})).data;
const entry=finance.profiles.find(p=>p.collection_id===newCollection.id);
await post('finance','/profiles/'+entry.id+'/decision',{approve:true});
await post('seller','/collections/'+newCollection.id+'/publish',{});
const transfer=await post('student','/collections/'+newCollection.id+'/orders',{offer:(await request('/store/'+newCollection.id)).data.offers[0].id,shirtSize:'M'});
await post('seller','/orders/'+transfer.id+'/decision',{approve:true});
await post('student','/orders/'+transfer.id+'/transfer',{reference:'DEMO-'+Date.now()});
await post('finance','/orders/'+transfer.id+'/confirm',{approve:true});
assert.equal((await request('/orders/'+transfer.id,{as:'student'})).data.status,'PAID');
const selection={offer:'combo',hoodieSize:'L',shirtSize:'M'};
await post('external','/collections/circuit/orders',selection,403);
const order=await post('student','/collections/circuit/orders',selection);
await post('student','/orders/'+order.id+'/checkout',{},409);
await post('seller','/orders/'+order.id+'/decision',{approve:true});
assert.equal((await post('student','/orders/'+order.id+'/checkout',{})).demo,true);
await post('student','/orders/'+order.id+'/simulate',{});
await post('student','/orders/'+order.id+'/simulate',{},409);
const detail=(await request('/orders/'+order.id,{as:'student'})).data;
assert.equal(detail.amount,114900);
assert.equal(detail.status,'PAID');
assert.deepEqual(detail.garments.map(g=>[g.garment,g.size_code]),[['hoodie','L'],['shirt','M']]);
await post('seller','/orders/'+order.id+'/fulfill',{});
await post('seller','/orders/'+order.id+'/fulfill',{});
assert.equal((await request('/orders/'+order.id,{as:'student'})).data.status,'COLLECTED');
const production=(await request('/collections/circuit/production',{as:'seller'})).data;
assert.ok(production.some(g=>g.garment==='hoodie'&&g.size_code==='L'));
assert.ok(production.some(g=>g.garment==='shirt'&&g.size_code==='M'));
console.log('PASS: proposal, campus isolation, catalog access, direct payment approval, combo, simulated checkout, duplicate prevention, production, pickup.');

const samples=[];
for(let i=0;i<65;i++){
  const start=performance.now();
  await request('/store/circuit');
  if(i>=5)samples.push(performance.now()-start);
}
samples.sort((a,b)=>a-b);
const pct=p=>samples[Math.ceil(p*samples.length)-1].toFixed(1);
console.log(`Warm storefront API, 60 sequential local requests: p50 ${pct(.5)} ms, p95 ${pct(.95)} ms.`);
