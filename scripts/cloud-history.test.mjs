import {HistoryState} from "../server/conversation-history.mjs";
import assert from "node:assert/strict";
import test from "node:test";
import {createHash} from "node:crypto";
import {handleArchive} from "../server/api/archive.mjs";
import {transact,companionOrigin} from "../server/cloud-history.mjs";
import {BlobPreconditionFailedError} from "../server/node_modules/@vercel/blob/dist/index.js";

test("separate cloud requests pair, stream, recall, notify and revoke across cold starts", async t=>{
  const bearer="a".repeat(64);
  const beforeEnv=process.env.DIGIEYE_DEVICE_SHA256;
  process.env.DIGIEYE_DEVICE_SHA256=createHash("sha256").update(bearer).digest("hex");
  t.after(()=>{if (beforeEnv) process.env.DIGIEYE_DEVICE_SHA256=beforeEnv;else delete process.env.DIGIEYE_DEVICE_SHA256;});
  let data={sessions:[],vapid:{publicKey:"test"}},rev=0, notifications=0,conflict=false;
  const transaction=op=>transact(op,async()=>({state:structuredClone(data),etag:String(rev)}),
    async(_path,raw,opts)=>{
      if (conflict) {conflict=false;data.concurrent=true;rev++;throw new BlobPreconditionFailedError();}
      assert.equal(opts.ifMatch,String(rev));rev++;data=JSON.parse(raw);
    },async()=>{notifications++;});
  async function req(op,method,input,headers={}) {
    return handleArchive(new Request(companionOrigin+"/api/archive?op="+op,{method,headers,body:input && JSON.stringify(input)}),transaction,async()=>({score:3,outcome:"Partial",observations:[],suggestions:[{change:"Improve feedback",evidence:"No receipt",test:"Confirm outcome"}]}));
  }
  const phone=async input=>{const r=await req("phone","POST",input,{authorization:"Bearer "+bearer});assert.equal(r.status,200);return r.json();};
  const browser=(op,input,cookie)=>req(op,input ? "POST":"GET",input,{origin:companionOrigin,cookie:cookie??""});
  const started=Date.now()-60000;
  const saved={id:"a".repeat(16),version:1,started,lines:[{role:"You",text:"Bilingual notes"}],ended:true};
  await phone({action:"update",session:saved});
  let {code}=await phone({action:"pair"});
  for(let i=0;i<5;i++) assert.equal((await browser("pair",{code:code==="00000001"?"00000002":"00000001"})).status,403);
  assert.equal((await browser("pair",{code})).status,403);
  ({code}=await phone({action:"pair"}));
  const credential=(await browser("pair",{code})).headers.get("set-cookie").split(";")[0];
  assert.equal((await browser("pair",{code})).status,403);
  assert.deepEqual((await (await browser("history",undefined,credential)).json()).sessions,[]);
  data.subscription={endpoint:"test"};
  const live={...saved,id:"b".repeat(16),started:Date.now()+1,ended:false};
  await phone({action:"update",session:live});
  const history=await (await browser("history",undefined,credential)).json();
  assert.equal(history.reviews,true);
  let shared=history.sessions;
  assert.equal(shared.length,1);assert.equal(shared[0].ended,false);
  conflict=true;
  const final={...live,version:2,ended:true,offset:1,lines:[{role:"DigiEye",text:"We drafted the letter."}]};
  await phone({action:"update",session:final});
  await phone({action:"update",session:final});
  assert.ok(data.concurrent);assert.equal(notifications,1);
  assert.equal(data.sessions[0].review.score,3);
  const decision={id:live.id,index:0,choice:"approved"};
  assert.equal((await browser("review-choice",decision,credential)).status,200);
  assert.equal(data.sessions[0].review.suggestions[0].decision,"approved");
  assert.equal((await browser("review-choice",{...decision,id:saved.id},credential)).status,404);
  assert.equal((await phone({action:"list"})).sessions[0].review,undefined);
  const recall=await phone({action:"recall",mode:"latest",before:live.started+1});
  assert.equal(recall.recent.at(-1).text,"We drafted the letter.");
  assert.equal((await req("unpair","POST",{},{origin:"https://other.example",cookie:credential})).status,403);
  await browser("unpair",{},credential);assert.equal((await browser("history",undefined,credential)).status,403);
  ({code}=await phone({action:"pair",includeArchive:true}));
  const archived=(await browser("pair",{code})).headers.get("set-cookie").split(";")[0];
  shared=(await (await browser("history",undefined,archived)).json()).sessions;
  assert.equal(shared.length,2);assert.equal(shared[0].lines.length,2);
});

test("calibration sync preserves a validated profile, detects stale replacement and propagates removal",()=>{
  const h=new HistoryState({sessions:[]},companionOrigin);
  h.save=()=>{};
  const row=Array(12).fill(4), t=Array(15).fill(row);
  const profile={name:"Moto",version:1,threshold:.2,templates:[t,t]};
  assert.throws(()=>h.setWakeProfile({...profile,templates:[t]},0));
  h.setWakeProfile({...profile,rawAudio:"not retained"},0);
  assert.throws(()=>h.setWakeProfile(null,0));
  assert.equal(h.phone({action:"assistant_name"}).wakeProfile,undefined);
  assert.deepEqual(h.phone({action:"assistant_name",wakeRevision:0}).wakeProfile,{revision:1,profile});
  assert.equal(h.phone({action:"assistant_name",wakeRevision:1}).wakeProfile,undefined);
  assert.deepEqual(h.calibrationStatus(),{revision:1,applied:1,configured:true});
  h.setWakeProfile(null,1);
  assert.deepEqual(h.phone({action:"assistant_name",wakeRevision:1}).wakeProfile,{revision:2,profile:null});
});

test("an archive outage identifies the unavailable feature without reporting an empty history", async()=>{
  const request=new Request(companionOrigin+"/api/archive?op=history",{headers:{cookie:"digieye="+"a".repeat(64)}});
  const response=await handleArchive(request,async()=>{throw Error("fixture storage unavailable")});
  assert.equal(response.status,503);
  const body=await response.json();
  assert.equal(body.code,"history_unavailable");
  assert.equal(body.sessions,undefined);
});

test("a storage outage while checking a connected account never prompts for a new login", async t=>{
  const {createProviders}=await import("../server/providers.mjs");
  const failure=Error("fixture storage unavailable");
  const accounts=createProviders({read:async()=>{throw failure}});
  const previous=process.env.DIGIEYE_GOOGLE_CLIENT_ID;
  process.env.DIGIEYE_GOOGLE_CLIENT_ID="fixture";
  t.after(()=>{if(previous===undefined)delete process.env.DIGIEYE_GOOGLE_CLIENT_ID;else process.env.DIGIEYE_GOOGLE_CLIENT_ID=previous});
  await assert.rejects(accounts.providerAction("status",{}),e=>e===failure);
});
