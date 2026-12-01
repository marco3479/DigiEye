import assert from "node:assert/strict";
import test from "node:test";
import {providerError} from "../server/provider-error.mjs";

import { mkdtemp, copyFile, writeFile, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { pathToFileURL } from "node:url";

test("an exhausted project and a temporarily busy provider have distinct receipts", () => {
  assert.equal(providerError(429, "credit_balance_exhausted").code, "quota_exhausted");
  assert.equal(providerError(429, "insufficient_quota").code, "quota_exhausted");
  assert.equal(providerError(429, "rate_limit_exceeded").code, "rate_limited");
  assert.equal(providerError(503).code, "provider_error");
});

async function fixture(t, module, service) {
  const dir = await mkdtemp(join(tmpdir(), "digieye-test-"));
  t.after(() => rm(dir, {recursive:true, force:true}));
  for (const file of ["device.mjs",module+".mjs","diagnostics.mjs","error-details.cjs"]) await copyFile(new URL("../server/" + file, import.meta.url), join(dir,file));
  if (service) {
    const env = "DIGIEYE_" + service.toUpperCase() + "_CLIENT_ID";
    const old = process.env[env];
    process.env[env] = "fixture";
    t.after(() => { if (old === undefined) delete process.env[env]; else process.env[env] = old; });
    await writeFile(join(dir,".env.oauth-" + service), JSON.stringify({access_token:"fixture",expires_at:Date.now()+600000}));
  }
  return import(pathToFileURL(join(dir,module + ".mjs")));
}
function transport(t, replies) {
  const requests = [];
  t.mock.method(globalThis, "fetch", async (url, options) => {
    requests.push({url, options});
    assert.ok(replies.length, "Unexpected provider request");
    const body = replies.shift();
    return body instanceof Response ? body : Response.json(body);
  });
  return requests;
}
for (const partial of [false,true]) {
  test("Google document " + (partial ? "partial failure keeps a distinct receipt" : "creates the approved exact text"), async t => {
    const {providerAction} = await fixture(t, "providers", "google");
    const requests = transport(t, [{documentId:"doc-1"}, partial ? new Response(null,{status:503}) : {}]);
    const result = await providerAction("export", {title:"My note",text:"One\n\nTwo."});
    assert.equal(result.documentId, "doc-1");
    assert.match(result.result, partial ? /contents could not be verified/ : /Exported My note/);
    assert.deepEqual(JSON.parse(requests[0].options.body), {title:"My note"});
    assert.equal(JSON.parse(requests[1].options.body).requests[0].insertText.text,"One\n\nTwo.");
    assert.equal(requests.length,2);
  });
}
test("X reads mentions for the connected identity and retains exact post IDs", async t => {
  const {providerAction} = await fixture(t,"providers","x");
  const requests = transport(t,[{data:{id:"account"}},{data:[{id:"022",author_id:"u",text:"Meeting?"}],includes:{users:[{id:"u",username:"robin"}]}}]);
  assert.deepEqual(await providerAction("mentions",{}),{mentions:[{id:"022",author:"robin",text:"Meeting?"}]});
  assert.match(requests[1].url,/users\/account\/mentions/);
});
test("cloud coding reports the actual turn result and follows up in the same hosted session", async t => {
  const {codingJob} = await fixture(t,"work");
  const run = (action, task) => codingJob({action,task},{Authorization:"Bearer fixture"});
  const requests = transport(t,[{id:"job-1"},{data:[{id:"turn-1",status:"completed"}]},
    {data:[{type:"message",role:"assistant",phase:"final_answer",content:[{type:"output_text",text:"1 test passed."}]}]}, {}, {}]);
  assert.match((await run("status")).result,/No cloud/);
  await run("start","Write a sample test");
  assert.equal((await run("status")).result,"completed. 1 test passed.");
  await run("follow_up","Read the diff");
  await run("cancel");
  assert.ok(requests.slice(1).every(req => req.url.includes("/job-1/")));
  assert.equal(JSON.parse(requests.at(-1).options.body).events[0].type,"agent.session.input.cancel");
});
test("cloud submission error never leaves a successful job receipt", async t => {
  const {codingJob} = await fixture(t,"work");
  transport(t,[new Response(null,{status:429})]);
  await assert.rejects(codingJob({action:"start",task:"Run tests"},{}),/429/);
  assert.match((await codingJob({action:"status"},{})).result,/No cloud/);
});

test("Gmail previews carry message IDs; full reads decode plain text", async t => {
  const {gmailAction}=await import("../server/gmail.mjs");
  const seen=[];
  const msg={id:"abc",snippet:"A preview",payload:{mimeType:"multipart/alternative",headers:[{name:"Subject",value:"Garden"}],parts:[{mimeType:"text/plain",body:{data:Buffer.from("Green beans").toString("base64url")}}]}};
  const api=async url=>{seen.push(url);return url.includes("maxResults")?{messages:[{id:"abc"}],nextPageToken:"next"}:msg};
  const page=await gmailAction("gmail_list",{query:"in:inbox from:robin"},api);
  assert.equal(page.next,"next");assert.equal(page.messages[0].subject,"Garden");
  assert.equal(new URL(seen[0]).searchParams.get("q"),"in:inbox from:robin");
  assert.equal((await gmailAction("gmail_read",{id:"abc"},api)).body,"Green beans");
});
test("Gmail drafts stay unsent, reject changed drafts and preserve other editors' drafts",async()=>{
  const {gmailAction}=await import("../server/gmail.mjs");
  let write;
  const existing={message:{id:"m1",threadId:"t1",payload:{mimeType:"text/plain",headers:[{name:"X-DigiEye-Draft",value:"1"},{name:"Subject",value:"Original"}],body:{data:Buffer.from("blue").toString("base64url")}}}};
  const api=async(url,data,method)=>{if(!data)return existing;write={url,data,method};return {id:"draft1"}};
  assert.equal((await gmailAction("gmail_draft",{body:"blue",subject:"Original"},api)).draftId,"draft1");
  assert.equal(write.method,"POST");assert.match(write.url,/\/drafts$/);
  await assert.rejects(gmailAction("gmail_edit_draft",{id:"draft1",body:"green"},api),/Read the current draft/);
  await gmailAction("gmail_edit_draft",{id:"draft1",expected_message_id:"m1",subject:"New"},api);
  assert.equal(write.method,"PUT");assert.equal(write.data.message.threadId,"t1");
  assert.match(Buffer.from(write.data.message.raw,"base64url").toString(),/Ymx1ZQ==/);
  existing.message.payload.headers=[];
  await assert.rejects(gmailAction("gmail_edit_draft",{id:"draft1",expected_message_id:"m1",body:"x"},api),/Gmail app/);
  await assert.rejects(gmailAction("gmail_draft",{to:"a\r\nBcc: b",body:"x"},api),/single-line/);
});
test("X home feed preserves pagination and author IDs",async t=>{
  const {providerAction}=await fixture(t,"providers","x");
  const requests=transport(t,[{data:{id:"42"}},{data:[{id:"8",author_id:"7",text:"Hello"}],includes:{users:[{id:"7",username:"Robin"}]},meta:{next_token:"n2"}}]);
  const result=await providerAction("timeline",{page_token:"n1"});
  assert.equal(result.posts[0].author,"Robin");assert.equal(result.next,"n2");
  assert.match(requests[1].url,/timelines\/reverse_chronological/);
  assert.equal(new URL(requests[1].url).searchParams.get("pagination_token"),"n1");
});
test("HTML-only mail is readable, excludes remote image URLs and pages through long messages",async()=>{
  const {gmailAction}=await import("../server/gmail.mjs");
  const html='<p>Orchard &amp; garden</p><img src="https://tracking.invalid/beacon"><p>'+"beans ".repeat(800)+'</p><p>Final sentence.</p>';
  const api=async()=>({id:"html",payload:{mimeType:"text/html",body:{data:Buffer.from(html).toString("base64url")}}});
  const first=await gmailAction("gmail_read",{id:"html"},api);
  assert.match(first.body,/Orchard & garden/);assert.doesNotMatch(first.body,/tracking|<p>/);assert.equal(first.nextPage,2);
  assert.match((await gmailAction("gmail_read",{id:"html",page:2},api)).body,/Final sentence/);
});
