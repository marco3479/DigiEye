import assert from "node:assert/strict";
import {createHash} from "node:crypto";
import test from "node:test";
import voice from "../server/api/voice.mjs";
import {voiceRequest} from "../server/voice-request.mjs";

test("cloud voice authenticates a scoped device and preserves its configured name", async t => {
  const token = "a".repeat(64);
  const env = {...process.env,OPENAI_API_KEY:"fixture",DIGIEYE_DEVICE_SHA256:createHash("sha256").update(token).digest("hex")};
  t.mock.method(globalThis,"fetch", async (url, init) => {
    assert.equal(url,"https://api.openai.com/v1/live/sessions");
    const data=JSON.parse(init.body);
    assert.match(data.session.instructions,/Your spoken name is Moto/);
    return Response.json({transport:{sdp:"fixture answer"}});
  });
  const original = process.env;
  process.env=env;
  t.after(()=>{process.env=original;});
  const request = (op, body, bearer=token) => voice.fetch(new Request("https://example.test/api/voice?op="+op,{
    method:"POST",headers:{Authorization:"Bearer "+bearer,"X-DigiEye-Name":"Moto"},body}));
  assert.equal((await request("status","{}","b".repeat(64))).status,401);
  assert.equal((await request("status","{}")).status,200);
  assert.equal((await request("history","{}")).status,404);
  assert.equal((await request("session","invalid")).status,400);
  assert.deepEqual(await (await request("session","v=0\r\nm=audio\r\n")).json(),{sdp:"fixture answer"});
  delete env.DIGIEYE_DEVICE_SHA256;
  assert.equal((await request("status","{}")).status,503);
});

test("resumed voice receives the correction, consent boundary, and spoken recovery guidance",async t=>{
  let request;
  t.mock.method(globalThis,"fetch",async(_url,init)=>{
    request=JSON.parse(init.body).session;
    return Response.json({transport:{sdp:"answer"}});
  });
  const context=JSON.stringify({recentCallerInstructions:["Skip the ambiguous contact and check the next group."]});
  await voiceRequest({path:"/session-continue",phoneTools:5,name:"Moto",headers:{},
    read:async()=>Buffer.from(JSON.stringify({sdp:"v=0\r\nm=audio\r\n",context}))},()=>{});
  assert.match(request.input.at(-1).content[0].text,/resume any unfinished read-only work/);
  assert.match(request.input.at(-1).content[0].text,/fresh approval/);
  assert.match(request.input[0].content[0].text,/Skip the ambiguous contact/);
  assert.match(request.instructions,/If the prior goal is still unclear.*ask one question/);
  assert.match(request.instructions,/After the retry, read the resulting screen/);
});

test("an upstream error correlates both request IDs with redacted provider detail",async t=>{
  const token="b".repeat(64), requestId="bb62db95-4e64-45e5-b080-09c4c0d6e531";
  const original=process.env;
  process.env={...original,OPENAI_API_KEY:"fixture",DIGIEYE_DEVICE_SHA256:createHash("sha256").update(token).digest("hex")};
  t.after(()=>{process.env=original;});
  const logs=[];t.mock.method(console,"error",line=>logs.push(JSON.parse(line)));
  t.mock.method(globalThis,"fetch",async()=>Response.json({error:{type:"server_error",code:"upstream_timeout",
    message:"worker timed out. access_token=private-credential",param:"session.audio"},input:"private input"},
    {status:503,headers:{"x-request-id":"req_provider123"}}));
  const response=await voice.fetch(new Request("https://example.test/api/voice?op=session",{method:"POST",
    headers:{authorization:"Bearer "+token,"x-digieye-request-id":requestId},body:"v=0\r\nm=audio\r\n"}));
  assert.equal(response.headers.get("x-digieye-request-id"),requestId);
  assert.ok(logs.some(l=>l.requestId===requestId && l.upstreamRequestId==="req_provider123" &&
    l.error.message.includes("worker timed out") && l.error.param==="session.audio"));
  assert.ok(!JSON.stringify(logs).includes("private-"));
  assert.ok(!JSON.stringify(logs).includes("private input"));
  assert.equal((await response.json()).code,"provider_error");
});

test("both voice roles receive the farewell action and the group tool requires a capable handset",async t=>{
  let session;
  t.mock.method(globalThis,"fetch",async(_url,init)=>{
    session=JSON.parse(init.body).session;
    return Response.json({transport:{sdp:"answer"}});
  });
  for (const version of [6,7,8]) {
    await voiceRequest({path:"/session",phoneTools:version,name:"Moto",headers:{},
      read:async()=>Buffer.from("v=0\r\nm=audio\r\n")},()=>{});
    for (const instructions of [session.instructions,session.delegation.responses.instructions]) {
      assert.match(instructions,/first farewell.*invoke end_voice/);
      assert.match(instructions,/¿Quieres silenciar/);
    }
    assert.equal(session.delegation.responses.tools.some(t=>t.name==="group_ringtone"),version>=7);
    assert.equal(session.delegation.responses.tools.some(t=>t.name==="message_announcements"),version>=8);
  }
});

test("a post-memo session tells both the voice agent and delegated worker what the caller means by it",async t=>{
  let input;
  t.mock.method(globalThis,"fetch",async (_url,options)=>{
    input=JSON.parse(options.body);
    return Response.json({transport:{sdp:"answer"}});
  });
  for (const path of ["/session-after-memo","/session-after-memo-es"]) {
    await voiceRequest({path,phoneTools:8,name:"Digi",headers:{},read:async()=>Buffer.from("v=0\r\nm=audio")},()=>{});
    for (const instructions of [input.session.instructions,input.session.delegation.responses.instructions]) {
      assert.match(instructions,/just saved a memo/);
      assert.match(instructions,/successful Home change receipt/);
    }
  }
});
