import test from "node:test";
import assert from "node:assert/strict";
import {cloudScript} from "../server/cloud-script.mjs";
import {createProviders} from "../server/providers.mjs";
import {createHash} from "node:crypto";
import servicesApi from "../server/api/services.mjs";

test("replaying a script restores results and never returns a prior phone action",async()=>{
  const code='const v=yield phone("battery",{});yield phone("note",{action:"create",text:String(v.level)});return "Saved"';
  const first=await cloudScript({action:"start",code});
  const steps=[{call:first.call,receipt:{level:70}}];
  const second=await cloudScript({action:"replay",code,steps});
  assert.deepEqual(second.call.args,{action:"create",text:"70"});
  const done=await cloudScript({action:"replay",code,steps:[...steps,{call:second.call,receipt:"OK"}]});
  assert.equal(done.result,"Saved");
  await assert.rejects(cloudScript({action:"replay",code,steps:[{call:{name:"wrong"}}]}),/changed during replay/);
});
test("cloud OAuth state survives cold starts, is bound to its service and is single-use",async t=>{
  t.mock.method(globalThis,"fetch",async()=>Response.json({access_token:"fixture",refresh_token:"fixture",expires_in:3600}));
  const prior=process.env.DIGIEYE_GOOGLE_CLIENT_ID;
  process.env.DIGIEYE_GOOGLE_CLIENT_ID="fixture";t.after(()=>{if(prior)process.env.DIGIEYE_GOOGLE_CLIENT_ID=prior;else delete process.env.DIGIEYE_GOOGLE_CLIENT_ID;});
  const map=new Map(),store={read:k=>map.get(k),write:(k,v)=>map.set(k,v),consume:(k,id)=>{const v=map.get(k);if(v?.state!==id)return;map.delete(k);return v;}};
  const origin="https://example.test";
  const auth=new URL((await createProviders(store,origin).beginConnection("gmail")).url);
  assert.equal(auth.searchParams.get("redirect_uri"),origin+"/oauth/gmail");
  const callback=new URL(origin+"/oauth/gmail?code=example");callback.searchParams.set("state",auth.searchParams.get("state"));
  const other=new URL(callback);other.pathname="/oauth/x";
  await assert.rejects(createProviders(store,origin).completeConnection(other),/expired/);
  await createProviders(store,origin).completeConnection(callback);
  await assert.rejects(createProviders(store,origin).completeConnection(callback),/expired/);
  assert.ok(map.has("oauth-gmail"));
});
test("cloud services require the device and zero-budget X operations never call the provider",async t=>{
  const token="1".repeat(64);
  const orig=process.env;process.env={...orig,DIGIEYE_DEVICE_SHA256:createHash("sha256").update(token).digest("hex"),DIGIEYE_X_PAID_READS:"0"};
  t.after(()=>{process.env=orig;});
  t.mock.method(globalThis,"fetch",()=>assert.fail("External request with a zero budget"));
  for (const action of ["timeline","mentions"]) {
    const post=bearer=>servicesApi.fetch(new Request("https://example.test/api/services?op=provider",{method:"POST",headers:{authorization:"Bearer "+bearer},body:JSON.stringify({action})}));
    assert.equal((await post("invalid")).status,401);
    assert.equal((await (await post(token)).json()).usePhone,true);
  }
});
