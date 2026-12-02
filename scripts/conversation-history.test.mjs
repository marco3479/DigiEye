import test from "node:test";
import assert from "node:assert/strict";
import {mkdtempSync,rmSync} from "node:fs";
import {tmpdir} from "node:os";
import {join} from "node:path";
import {ConversationHistory,HistoryState} from "../server/conversation-history.mjs";

test("pairing only shares subsequent conversations and notifies once across repeated writes", t => {
  const dir=mkdtempSync(join(tmpdir(),"digieye-history-"));
  t.after(()=>rmSync(dir,{recursive:true,force:true}));
  const pushes=[], h=new ConversationHistory(dir,"https://home",sub=>pushes.push(sub));
  const session={id:"12345678-0123456789",started:Date.now()-10000,ended:false,version:1,lines:[{role:"You",text:"hello"}]};
  h.phone({action:"update",session});
  const {code}=h.phone({action:"pair"});
  const token=h.redeem(code);
  assert.ok(h.authorized(token)); assert.equal(h.redeem(code),undefined);
  assert.deepEqual(h.sessions(true),[]);
  h.update({...session,ended:true,version:2});
  const next={...session,id:"12345678-0123456790",started:Date.now()+1};
  h.update(next);
  const done={...next,ended:true,version:2,lines:[...next.lines,{role:"DigiEye",text:"Hello."}]};
  h.update(done); h.update(next); h.update(done);
  assert.equal(h.sessions(true).length,1); assert.equal(pushes.length,1);
  assert.deepEqual(new ConversationHistory(dir).sessions(true)[0].lines,done.lines);
  h.phone({action:"revoke"});assert.equal(h.authorized(token),false);assert.deepEqual(h.sessions(true),[]);
  assert.equal(h.sessions().length,2);
});

test("agent-written script branches on a device receipt, deduplicates next and terminates runaway code",async()=>{
  const {scriptStep}=await import("../server/phone-scripts.mjs");
  const first=await scriptStep({action:"start",code:"const s=yield phone('screen',{action:'read'}); if(s.items[0].checked) return s.items[0].label; return 'off';"});
  assert.equal(first.call.name,"screen");
  const next={action:"next",id:first.id,step:first.step,receipt:{items:[{checked:true,label:"Bluetooth"}]}};
  assert.deepEqual(await scriptStep(next),{done:true,result:"Bluetooth"});
  await assert.rejects(scriptStep(next),/expired/);
  await assert.rejects(scriptStep({action:"start",code:"while(true) {}"}),/limit/);
  const isolated=await scriptStep({action:"start",code:"return [typeof process,typeof fetch, typeof require];"});
  assert.deepEqual(isolated.result,["undefined","undefined","undefined"]);
});

test("a multi-step script gets parsed phone state, respects cancellation and stops on disconnect",async()=>{
  const {createRequire}=await import("node:module");
  const load=createRequire(import.meta.url)("./voice/modules.cjs");
  const {scriptStep}=await import("../server/phone-scripts.mjs");
  const {runPhoneScript}=load("phoneScript",{"../../modules/accessibility-capture":{default:{
    localScript:async body=>JSON.stringify(await scriptStep(JSON.parse(body)))
  }}});
  const seen=[];
  const code="const s=yield phone('screen',{action:'read'}); const names=s.items.filter(i=>i.checked).map(i=>i.label); return yield phone('note',{action:'create',title:'Enabled settings',text:names.join(', ')});";
  const result=await runPhoneScript(code,()=>true,async(name,args)=>{
    seen.push(name);
    if(name==="screen") return JSON.stringify({items:[{label:"Captions",checked:true},{label:"Magnification",checked:false}]});
    assert.equal(args.text,"Captions");return "Saved Enabled settings.";
  });
  assert.deepEqual(seen,["screen","note"]);assert.equal(result,"Saved Enabled settings.");
  let count=0;
  const cancelled=await runPhoneScript("yield phone('communicate',{}); return yield phone('communicate',{});",()=>true,async()=>{count++;return "Cancelled.";});
  assert.equal(cancelled,"Cancelled.");assert.equal(count,1);
  await assert.rejects(runPhoneScript("yield phone('shell',{});",()=>true,async()=>assert.fail()),/unavailable/);
  assert.equal(await runPhoneScript(code,()=>false,async()=>assert.fail()),"Session ended.");
});

test("loopback pairing preserves shared history and revokes with the original viewer",t=>{
  const dir=mkdtempSync(join(tmpdir(),"digieye-mac-"));
  t.after(()=>rmSync(dir,{recursive:true,force:true}));
  const h=new ConversationHistory(dir,"https://home");
  const viewer=h.redeem(h.phone({action:"pair"}).code);
  const code=h.phone({action:"mac_pair"}).code, mac=h.redeemMac(code);
  assert.ok(h.authorized(viewer)); assert.ok(h.authorizedMac(mac)); assert.equal(h.authorized(mac),false);
  assert.equal(h.redeemMac(code),undefined);
  h.phone({action:"revoke"}); assert.equal(h.authorizedMac(mac),false);
});

test("a long archived conversation accepts bounded overlapping updates and preserves completed lines",t=>{
  const dir=mkdtempSync(join(tmpdir(),"digieye-long-history-"));
  t.after(()=>rmSync(dir,{recursive:true,force:true}));
  const h=new ConversationHistory(dir),s={id:"deadbeef-deadbeef",started:1700000000000,ended:false};
  const lines=Array.from({length:720},(_,i)=>({role:i%2?"DigiEye":"You",text:"Line "+i}));
  let version=0;
  for(let i=0;i<lines.length;i+=80) {
    const batch={...s,version:++version,offset:i,lines:lines.slice(i,i+81),ended:i+81>=lines.length};
    assert.equal(h.update(batch).through,Math.min(i+81,720));
    h.update(batch);
  }
  assert.deepEqual(new ConversationHistory(dir).sessions()[0].lines,lines);
});

test("recall finds bilingual history, skips today's session and pages through entire long replies",t=>{
  const dir=mkdtempSync(join(tmpdir(),"digieye-recall-"));
  t.after(()=>rmSync(dir,{recursive:true,force:true}));
  const history=new ConversationHistory(dir);
  const id="12345678-abcdef01", current="12345678-abcdef02";
  const text="A".repeat(5800)+" reunión del jueves.";
  history.update({id,started:1,ended:false,version:1,lines:[
    {role:"You",text:"Review the agenda"},{role:"Phone",text:"Working cue"},{role:"DigiEye",text}]});
  history.update({id:current,started:2,ended:false,version:1,lines:[{role:"You",text:"What did we do?"}]});
  const recall=(input)=>history.phone({action:"recall",before:2,exclude:current,...input});
  assert.equal(recall({mode:"latest"}).id,id);
  const hit=recall({mode:"search",query:"reunion"}).matches[0];
  assert.equal(hit.id,id);
  assert.match(hit.excerpts[0].text,/reunión/);
  const page=recall({mode:"read",id,cursor:hit.excerpts[0].cursor});
  const rest=recall({mode:"read",id,cursor:page.next,offset:page.nextOffset});
  assert.equal(page.lines[0].text+rest.lines[0].text,text);
  assert.equal(rest.next,null);
  assert.deepEqual(recall({mode:"read",id:current}),{found:false});
});

test("a script can recover from a failed read and still respects a refusal",async()=>{
  const {createRequire}=await import("node:module");
  const load=createRequire(import.meta.url)("./voice/modules.cjs");
  const {scriptStep}=await import("../server/phone-scripts.mjs");
  const {runPhoneScript}=load("phoneScript",{"../../modules/accessibility-capture":{default:{
    localScript:async body=>JSON.stringify(await scriptStep(JSON.parse(body)))
  }}});
  const code="try {return yield phone('x_feed',{});} catch {return yield phone('read_app',{app:'x',action:'open_read'});}";
  const calls=[];
  const run=reason=>runPhoneScript(code,()=>true,async name=>{
    calls.push(name);
    if(name==="x_feed") throw Error(reason);
    return JSON.stringify({app:"com.twitter.android",items:[{label:"Following"}]});
  });
  assert.equal(JSON.parse(await run("Account unavailable")).items[0].label,"Following");
  assert.deepEqual(calls,["x_feed","read_app"]);
  calls.length=0;
  assert.match(await run("Permission was declined."),/declined/);
  assert.deepEqual(calls,["x_feed"]);
});

test("assistant name defaults to Digi, survives restart, and only current handset acknowledgements apply",t=>{
  const dir=mkdtempSync(join(tmpdir(),"digieye-name-"));
  t.after(()=>rmSync(dir,{recursive:true,force:true}));
  const h=new ConversationHistory(dir);
  assert.equal(h.assistantName().active,"Digi");
  const moto=h.phone({action:"assistant_name",name:"Moto"});
  const luna=h.setAssistantName("Luna");
  assert.equal(h.phone({action:"assistant_name_applied",revision:moto.revision,active:"Moto"}).active,"Digi");
  h.phone({action:"assistant_name_applied",revision:luna.revision,active:"Luna"});
  assert.equal(new ConversationHistory(dir).assistantName().active,"Luna");
  const unsupported=h.setAssistantName("Unrecognized");
  assert.equal(h.phone({action:"assistant_name_applied",revision:unsupported.revision,unsupported:true}).name,"Luna");
  assert.throws(()=>h.setAssistantName("two words"));
});

test("recall retains a correction and verified receipt across a long diagnostic trace",()=>{
  const state={sessions:[{id:"sample",started:1,ended:true,lines:[
    {role:"You",text:"Skip the ambiguous contact. Try the other group."},
    {role:"Phone",text:"Verified ringtone for nine contacts."},
    {role:"Phone",text:"Error detail · server stack for the admin"},
    ...Array.from({length:90},(_,i)=>({role:"Phone",text:"Action "+i+" returned · screen · 40 ms"}))]}]};
  const history=new HistoryState(state,"");
  const latest=history.recall({mode:"latest",before:2});
  assert.equal(latest.lineCount,2);
  assert.match(latest.lastRequests[0].text,/Skip the ambiguous/);
  assert.match(latest.recent.at(-1).text,/Verified ringtone/);
  assert.deepEqual(latest.verifiedReceipts,latest.recent.slice(-1));
  assert.equal(history.sessions()[0].lines.length,93);
});

test("latest surfaces the earlier target and exclusions when the last caller only said continue",()=>{
  const entry=(id,started,lines)=>({id,started,ended:true,lines});
  const state={sessions:[entry("current",4,[{role:"You",text:"excluded"}]),
    entry("latest",3,[{role:"You",text:"Continue what we were doing."}]),
    entry("targets",2,[{role:"You",text:"Check Robin. Skip the ambiguous contact."},
      {role:"DigiEye",text:"I will set it."},{role:"Phone",text:"History lookup · admin only"}]),
    entry("done",1,[{role:"You",text:"Use this tone."},{role:"Phone",text:"Verified tone for two contacts."}])]};
  const out=new HistoryState(state,"").recall({mode:"latest",before:4,exclude:"current"});
  assert.deepEqual(out.preceding.map(s=>s.id),["targets","done"]);
  assert.match(out.preceding[0].lastRequests[0].text,/Skip the ambiguous/);
  assert.deepEqual(out.preceding[0].verifiedReceipts,[]);
  assert.equal(out.preceding[1].verifiedReceipts.length,1);
  assert.doesNotMatch(JSON.stringify(out),/admin only|I will set it|excluded/);
});
