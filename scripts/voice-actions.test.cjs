const test = require("node:test");
const assert = require("node:assert/strict");
const load = require("./voice/modules.cjs");

function phoneFixture() {
  const calls = [], reviews = [], spokenReviews = [], permissions = [];
  const state = { book: "{}", approve: true, current: true, denied: null };
  const results = {
    resolve: "+12025550123",
    prepare_contact_change: JSON.stringify({ id: 42, contact: 7, name: "Robin", before: "old@example.org", after: "new@example.org", mime: "email" }),
    selected_memo: JSON.stringify({ id: "memo-one.m4a", recorded: "Friday at four" }),
    transcribe: JSON.stringify({ text: "Save the blue receipt." }),
    coding: JSON.stringify({ result: "completed" }), provider: JSON.stringify({ result: "Exported" }),
  };
  async function invoke(name, raw) {
    calls.push([name, JSON.parse(raw)]);
    if (results[name] instanceof Error) throw results[name];
    return results[name] ?? name;
  }
  const phone = {
    isPhoneLocked: () => !!state.locked,
    autoTranscribe: () => !!state.cloud,
    speakAndWait: async message => { calls.push(["speech", message]); },
    screenAction: invoke, phoneAction: invoke, liveRequest: invoke, readNotes: () => state.book, saveNotes: value => { state.book = value; },
  };
  const api = load("actions", {
    "../../modules/accessibility-capture": { default: phone },
    "react-native": { PermissionsAndroid: {
      PERMISSIONS: Object.fromEntries(["READ_CONTACTS","WRITE_CONTACTS","CALL_PHONE","SEND_SMS","READ_SMS","READ_CALENDAR"].map(p => [p,p])),
      RESULTS: { GRANTED: "granted" }, check: async () => false,
      request: async p => { permissions.push(p); return state.denied === p ? "denied" : "granted"; },
    } },
  });
  async function run(name, args = {}, handsFree = false) {
    return api.runTool(name, args, () => state.current,
      async seconds => { calls.push(["record", seconds ? {seconds} : {}]); return "Recording"; },
      async (title, detail, spoken) => { reviews.push([title, detail]); spokenReviews.push(spoken ?? detail); state.onReview?.(); return state.approve; }, handsFree);
  }
  return { run, calls, reviews, spokenReviews, permissions, state, results };
}

for (const [channel, title] of [["sms","Send text message?"],["call","Place call?"],["whatsapp","Open WhatsApp draft?"]]) {
  for (const consent of [true, false]) {
    test(channel + " with " + (consent ? "confirmation" : "cancellation"), async () => {
      const f = phoneFixture();
      f.state.approve = consent;
      const args = { channel, recipient: "Robin", ...(channel === "call" ? {} : { message: "Arriving at four." }) };
      await f.run("communicate", args);
      assert.deepEqual(f.reviews, [[title, ["Robin", "+12025550123", args.message].filter(Boolean).join(". ")]]);
      assert.equal(f.spokenReviews[0], ["Robin", "Phone number. plus one, two zero two, five five five, zero one two three", args.message && "Message. " + args.message].filter(Boolean).join(". "));
      const sends = f.calls.filter(([op]) => op === "communicate");
      assert.deepEqual(sends, consent ? [["communicate", { ...args, number: "+12025550123" }]] : []);
    });
  }
}
test("an ambiguous name, denied permission and a session ended at review cannot dispatch", async () => {
  for (const condition of ["ambiguous", "denied", "ended"]) {
    const f = phoneFixture();
    if (condition === "ambiguous") f.results.resolve = Error("Several contacts");
    if (condition === "denied") f.state.denied = "SEND_SMS";
    if (condition === "ended") f.state.onReview = () => { f.state.current = false; };
    const action = f.run("communicate", { channel: "sms", recipient: "Robin", message: "Hello" });
    if (condition === "ended") assert.match(await action, /cancel/i);
    else await assert.rejects(action, /several|permission/i);
    assert.equal(f.calls.some(([op]) => op === "communicate"), false);
  }
});

const protectedActions = [
  ["contact", {action:"add", name:"Robin", email:"one@example.org"}, "create_contact", "one@example.org"],
  ["contact", {action:"update", name:"Robin", field:"email", value:"new@example.org"}, "apply_contact_change", "old@example.org"],
  ["memo", {action:"cloud_transcribe"}, "transcribe", "Friday at four"],
  ["export_note", {}, "provider", "Ideas"],
  ...["start","follow_up","cancel"].map(action => ["coding", {action, ...(action === "cancel" ? {} : {task:"Read sample.py"})}, "coding", action === "cancel" ? "Cancel" : "sample.py"]),
];
for (const [name, args, operation, readback] of protectedActions) {
  test([name, args.action, "requires fresh consent and executes once"].filter(Boolean).join(" "), async () => {
    for (const decision of ["cancel","ended","approve"]) {
      const f = phoneFixture();
      await f.run("note", {action:"create", title:"Ideas", text:"Exact local paragraph."});
      f.state.approve = decision !== "cancel";
      if (decision === "ended") f.state.onReview = () => { f.state.current = false; };
      await f.run(name, args);
      assert.equal(f.reviews.length, 1);
      assert.ok(f.reviews[0][1].includes(readback));
      const executed = f.calls.filter(([op]) => op === operation);
      assert.equal(executed.length, decision === "approve" ? 1 : 0);
      if (!executed.length) continue;
      if (operation === "apply_contact_change") assert.deepEqual(executed[0][1], JSON.parse(f.results.prepare_contact_change));
      if (operation === "transcribe") {
        assert.deepEqual(executed[0][1], {id:"memo-one.m4a"});
        assert.deepEqual(f.calls.find(([op])=>op==="store_memo_transcript")[1],{id:"memo-one.m4a",text:"Save the blue receipt."});
        assert.deepEqual(JSON.parse(f.state.book).notes.at(-1).paragraphs, ["Save the blue receipt."]);
      }
      if (operation === "provider") assert.deepEqual(executed[0][1], {action:"export", title:"Ideas", text:"Exact local paragraph."});
    }
  });
}
test("failed and empty transcriptions preserve the selected note", async () => {
  for (const result of [Error("offline"), JSON.stringify({text:" "})]) {
    const f = phoneFixture();
    await f.run("note", {action:"create",title:"Ideas",text:"Original."});
    const before = f.state.book;
    f.results.transcribe = result;
    const request = f.run("memo", {action:"cloud_transcribe"});
    if (result instanceof Error) await assert.rejects(request, /offline/);
    else assert.match(await request, /no speech/i);
    assert.equal(f.state.book, before);
  }
});
for (const [name, args, op] of [
  ["inbox", {}, "inbox"], ["agenda", {}, "agenda"], ["whatsapp_notifications", {}, "whatsapp_notifications"],
  ["x_mentions", {}, "provider"], ["open_x", {reply_to:"1234", text:"Draft"}, "open_x"],
  ["coding", {action:"status"}, "coding"], ["memo", {action:"list"}, "list_memos"],
  ["memo", {action:"select", id:"memo-one.m4a"}, "select_memo"], ["contact", {action:"find",name:"Robin"}, "contact"],
]) {
  test("read or handoff route " + op + " " + (args.action ?? name), async () => {
    const f = phoneFixture();
    await f.run(name, args);
    assert.deepEqual(f.calls, [[op, name === "x_mentions" ? {action:"mentions"} : args]]);
    assert.equal(f.reviews.length, 0);
  });
}
test("incomplete SMS cannot present a send review", async () => {
  const f = phoneFixture();
  assert.match(await f.run("communicate", {channel:"sms",recipient:"Robin",message:" "}), /body/);
  assert.deepEqual(f.reviews, []); assert.deepEqual(f.calls, []);
});

test("a lesson describes practice without changing phone state", async () => {
  const f = phoneFixture();
  assert.match(await f.run("help", {topic:"home"}), /folder/i);
  assert.deepEqual(f.calls, []);
  assert.equal(f.state.book, "{}");
});
test("moving a Home item needs approval for its destination", async () => {
  const f = phoneFixture();
  const args = {action:"move", path:"Packing", destination_folder:"Trips"};
  f.state.approve = false;
  await f.run("home_files", args);
  assert.deepEqual(f.calls, []);
  assert.match(f.reviews[0][1], /Packing.*Trips/);
  f.state.approve = true;
  await f.run("home_files", args);
  assert.deepEqual(f.calls, [["home_files", args]]);
});

test("opening another app announces the handoff before Android opens it", async () => {
  const f = phoneFixture();
  await f.run("apps", {action:"open", name:"Settings"});
  assert.deepEqual(f.calls.map(([op]) => op), ["speech","apps"]);
  assert.match(f.calls[0][1], /Recent apps/);
});

test("hands-free keeps navigation available and checks the actual screen label before a consequential tap", async () => {
  const f = phoneFixture();
  const args = {action:"activate", screen:"1", id:"1-3", needs_review:false};
  assert.match(await f.run("screen", args), /enable hands-free/i);
  f.results.describe = "Apps";
  assert.equal(await f.run("screen", args, true), "activate");
  assert.deepEqual(f.reviews, []);
  f.results.describe = "Send";
  f.state.approve = false;
  assert.equal(await f.run("screen", args, true), "Cancelled.");
  assert.deepEqual(f.reviews, [["Activate this control?", "Send"]]);
  assert.equal(f.calls.filter(([op]) => op === "activate").length, 1);
  await f.run("apps", {action:"open", name:"Settings"}, true);
  assert.equal(f.calls.some(([op]) => op === "speech"), false);
});


test("a direct hands-free recording request is sufficient and keeps existing locked memos private", async () => {
  const f = phoneFixture();
  f.state.locked = true;
  assert.match(await f.run("memo",{action:"record"}), /Unlock/);
  for (const action of ["list","select","transcribe","review"]) assert.match(await f.run("memo",{action},true), /Unlock/);
  assert.equal(await f.run("memo",{action:"record"},true),"Recording");
  await f.run("memo",{action:"record",duration_seconds:15},true);
  assert.deepEqual(f.calls,[["record",{}],["record",{seconds:15}]]);
  assert.deepEqual(f.reviews,[]);
  f.state.current = false;
  assert.equal(await f.run("memo",{action:"record"},true),"Session ended.");
});


test("locked note creation never overwrites a saved note or reads it back", async () => {
  const f = phoneFixture();
  f.state.locked = true;
  const note = {action:"create",title:"Shopping",text:"Buy apples"};
  assert.equal(await f.run("note",note,true),"Saved Shopping.");
  assert.match(await f.run("note",{...note,text:"Replacement"},true),/unique note title/);
  assert.deepEqual(JSON.parse(f.state.book).notes,[{title:"Shopping",paragraphs:["Buy apples"]}]);
  assert.match(await f.run("note",{action:"read",title:"Shopping"},true),/Unlock/);
});

test("ordinary transcription reads the identified local memo without upload or a review", async () => {
  const f = phoneFixture();
  f.results.selected_memo = JSON.stringify({id:"memo-blue.m4a",hasTranscript:true});
  f.results.memo_transcript = "Bring the blue folder.";
  assert.match(await f.run("memo",{action:"transcribe",id:"memo-blue.m4a"}), /Rough offline draft.*Bring the blue folder/);
  assert.deepEqual(f.calls.map(([name])=>name),["selected_memo","memo_transcript"]);
  f.results.selected_memo = JSON.stringify({id:"memo-blue.m4a",hasTranscript:false});
  assert.match(await f.run("memo",{action:"transcribe"}),/no on-device transcript/i);
  assert.equal(f.reviews.length,0);
});

test("ringtone batch presents all resolved names once and applies only the observed plan",async()=>{
  const plan={tone:"Hello",uri:"test-tone",members:[{name:"Test One"},{name:"Test Two"}]};
  for (const approved of [false,true]) {
    const f=phoneFixture();
    f.results.ringtone_prepare=JSON.stringify(plan);
    f.state.approve=approved;
    await f.run("ringtones",{action:"assign",tone:"Hello",names:["Test One","Test Two"]});
    assert.deepEqual(f.reviews,[["Set contact ringtones?","Hello for Test One, Test Two."]]);
    assert.deepEqual(f.calls.filter(([op])=>op==="ringtone_apply"),approved ? [["ringtone_apply",plan]] : []);
  }
});

test("app reading waits for the selected app's actual window and keeps unrelated contents out",async()=>{
  const screens=[{app:"com.android.launcher",items:["private other window"]},{app:"com.whatsapp",items:["Chats"]}];
  const phone={isPhoneLocked:()=>false,isServiceEnabled:async()=>true,phoneAction:async()=> "Opening WhatsApp.",
    waitForVoiceTimer:async()=>{},screenAction:async()=>JSON.stringify(screens.shift())};
  const {readApp}=load("apps",{"../../modules/accessibility-capture":{default:phone}});
  assert.deepEqual(JSON.parse(await readApp("whatsapp","open_read",true,()=>true)),{app:"com.whatsapp",items:["Chats"]});
  phone.isPhoneLocked=()=>true;
  assert.match(await readApp("gmail","previews",true,()=>true),/unlock/i);
});

test("Home cleanup reviews the named batch once and honors a refusal before the first change",async()=>{
  for (const approve of [false,true]) {
    const f=phoneFixture();
    f.state.approve=approve;
    await f.run("home_files",{action:"delete",paths:["Practice/Old notes","Practice/List"]});
    assert.equal(f.reviews.length,1);
    assert.match(f.reviews[0][1],/Practice\/Old notes, Practice\/List/);
    assert.deepEqual(f.calls.map(([,args])=>args.path),approve?["Practice/Old notes","Practice/List"]:[]);
  }
});
test("cloud-first review waits for a saved bilingual transcript and keeps the rough draft opt-in on failure",async()=>{
  for (const offline of [false,true]) {
    const f=phoneFixture();
    f.state.cloud=true;
    f.results.selected_memo=JSON.stringify({id:"memo-one.m4a",hasTranscript:true,hasCloudTranscript:false});
    if(offline) f.results.transcribe=Error("No connection");
    const text=await f.run("memo",{action:"review"});
    assert.match(text,offline?/Cloud transcription is unavailable/:/blue receipt/);
    assert.equal(f.calls.some(([name])=>name==="memo_transcript"),false);
    assert.equal(f.calls.some(([name])=>name==="store_memo_transcript"),!offline);
    assert.equal(f.reviews.length,0);
  }
});

test("a changed screen yields the current controls and never automatically replays the tap", async () => {
  const f=phoneFixture();
  f.results.describe=Error("The screen changed. Read it again.");
  f.results.read='{"screen":"fresh","items":[{"id":"next","label":"Members"}]}';
  await assert.rejects(f.run("screen",{action:"activate",screen:"old",id:"stale"},true),/current screen: .*Members/);
  assert.deepEqual(f.calls.map(call=>call[0]),["describe","read"]);
  const count=f.calls.length;
  assert.match(await f.run("screen",{},true),/action missing/);
  assert.equal(f.calls.length,count);
});
