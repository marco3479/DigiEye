const test = require("node:test");
const assert = require("node:assert/strict");
const load = require("./voice/modules.cjs");
const tick = () => new Promise(resolve => setImmediate(resolve));
function deferred() {
  let resolve;
  const promise = new Promise(r => { resolve = r; });
  return { promise, resolve };
}

function connection({ mic, opening, journal, progress, diagnostic, locked=false, liveRequest=async () => JSON.stringify({sdp:"answer"}), handler = async () => "Saved", timer = ms => new Promise(r => setTimeout(r, ms)) } = {}) {
  const sent = [], status = [], reasons = [], transcripts = [], executed = [];
  let channel;
  const channels = [];
  const track = { enabled:true, stop() { this.stopped = true; } };
  const stream = { getAudioTracks: () => [track], getTracks: () => [track], release() { this.released = true; } };
  let peer;
  class Peer {
    constructor() { peer = this; this.iceGatheringState = "complete"; }
    getStats() { return Promise.resolve(new Map([["audio", { type:"outbound-rtp", kind:"audio", packetsSent:1 }]])); }
    createDataChannel() {
      channel = { readyState:"open", send: s => sent.push(JSON.parse(s)), close() { this.readyState = "closed"; } };
      channels.push(channel);
      return channel;
    }
    addTrack(track) { this.track = track; }
    getReceivers() { return []; }
    async createOffer() { return {sdp:"offer"}; }
    async setLocalDescription(d) { this.localDescription = d; }
    async setRemoteDescription(d) { this.remoteDescription = d; }
    close() { this.closed = true; }
  }
  const { LiveSession } = load("session", {
    "react-native-webrtc": {RTCPeerConnection:Peer, mediaDevices:{getUserMedia:() => mic?.promise ?? stream}},
    "../../modules/accessibility-capture": {default:{waitForVoiceTimer:timer,isPhoneLocked:()=>locked,liveRequest}},
  });
  const session = new LiveSession(s => status.push(s), s => reasons.push(s),
    async (...args) => { executed.push(args.slice(0, 2)); return handler(...args); }, s => transcripts.push(s), journal, progress, false, opening, false, diagnostic);
  const event = data => channel.onmessage({data:JSON.stringify(data)});
  return {session, get peer() { return peer; }, channels, event, sent, track, stream, status, reasons, transcripts, executed,
    cleanup() { session.close(); event({type:"session.closed"}); }};
}
const call = (id, args = '{"action":"read"}') => ({type:"function_call", name:"note", call_id:id, arguments:args});
const group = (id, event) => ({type:"response.event", delegation_id:id, event});

test("a closed transport before voice starts gets one new connection", async t => {
  const f = connection({timer:async () => {}});
  t.after(f.cleanup);
  await f.session.start();
  f.channels[0].onclose();
  await tick();
  assert.deepEqual(f.status, ["Reconnecting voice."]);
  assert.equal(f.channels[0].readyState, "closed");
  assert.equal(f.channels.length, 2);
  f.channels[1].onclose();
  assert.deepEqual(f.reasons, ["Voice connection closed."]);
  assert.equal(f.channels.length, 2);
});

test("mute and private output set while connecting apply to newly acquired tracks", async t => {
  const mic = deferred(), f = connection({mic});
  t.after(f.cleanup);
  const start = f.session.start();
  f.session.mute(true); f.session.quietOutput(true);
  mic.resolve(f.stream); await start;
  assert.equal(f.track.enabled, false);
  const remote = { enabled:true };
  f.peer.getReceivers = () => [{track:remote}];
  f.peer.ontrack();
  assert.equal(remote.enabled, false);
  f.session.mute(false);
  assert.equal(f.track.enabled, true);
});
test("ending while microphone permission is pending releases late media without offering it", async t => {
  const mic = deferred(), f = connection({mic});
  t.after(f.cleanup);
  const start = f.session.start();
  f.session.close(); mic.resolve(f.stream); await start;
  assert.equal(f.stream.released, true);
  assert.equal(f.peer.localDescription, undefined);
});
test("only input speech reaches review, and a brief outage preserves the peer", async t => {
  const f = connection(); t.after(f.cleanup); await f.session.start();
  f.event({type:"session.started"});
  await tick();
  f.event({type:"session.output_transcript.delta",delta:"Confirm action."});
  f.event({type:"session.input_transcript.delta",delta:"Cancel action."});
  assert.deepEqual(f.transcripts, ["Cancel action."]);
  assert.deepEqual(f.status, ["Listening"]);
  f.peer.connectionState = "disconnected"; f.peer.onconnectionstatechange();
  f.peer.connectionState = "connected"; f.peer.onconnectionstatechange();
  assert.deepEqual(f.reasons, []);
  assert.equal(f.channels.length,1);
});
test("an established session resumes once, preserves lock privacy, and discards stale actions", async t => {
  for (const locked of [true,false]) {
    const requests = [], log = [], cues = [], pending = deferred(), grace = deferred();
    const f = connection({locked, timer:ms=>ms===2500 ? grace.promise : ms===700 ? Promise.resolve() : new Promise(()=>{}),
      diagnostic:line=>log.push(line),progress:cue=>cues.push(cue),
      liveRequest:async (path,body)=>{requests.push({path,body});return '{"sdp":"answer"}';},
      handler:()=>pending.promise});
    t.after(f.cleanup); await f.session.start(); f.event({type:"session.started"}); await tick();
    f.event({type:"session.input_transcript.delta",delta:"Make a private note."});
    f.event(group("actions",{type:"response.completed",response:{output:[call("once"),call("queued")]}}));
    await tick();
    const original=f.peer, staleClose=f.channels[0].onclose;
    original.connectionState="disconnected"; original.onconnectionstatechange();
    assert.equal(f.channels.length,1);
    grace.resolve(); await tick();
    assert.equal(requests[1].path,"session-continue");
    const {context}=JSON.parse(requests[1].body);
    if (locked) assert.equal(context,""); else assert.match(context,/private note/);
    f.event({type:"session.started"}); await tick();
    const handoff = f.sent.filter(m=>m.type==="session.commentary.append").at(-1);
    assert.match(handoff.content,locked ? /no private checkpoint/i : /unfinished read-only/);
    assert.equal(f.sent.some(m=>m.type==="response.create"),!locked);
    staleClose(); pending.resolve("Saved."); await tick();
    f.event(group("duplicate",{type:"response.completed",response:{output:[call("once")]}})); await tick();
    assert.deepEqual(f.reasons,[]); assert.equal(f.channels.length,2);
    assert.equal(f.executed.length,1); assert.ok(!f.sent.some(m=>m.type==="response.item.create"));
    assert.ok(cues.includes("returned")); assert.ok(log.some(s=>/microphone is sending/i.test(s)));
    assert.ok(log.some(s=>/Action 1 returned/.test(s)));
    assert.ok(!log.some(s=>s.includes("private note")));
  }
});
test("a long outage has a bounded retry budget, and ending during backoff cancels recovery", async t => {
  for (const stop of [false,true]) {
    let attempts=0;
    const gate=deferred();
    const f=connection({timer:()=>stop ? gate.promise : Promise.resolve(),liveRequest:async()=>{
      if (++attempts>1) throw Error("offline");
      return '{"sdp":"answer"}';
    }});
    t.after(()=>f.session.close(true)); await f.session.start(); f.event({type:"session.started"}); await tick();
    f.peer.connectionState="failed"; f.peer.onconnectionstatechange();
    if(stop){f.session.close(true);gate.resolve();}
    await tick(); await tick();
    assert.equal(attempts,stop?1:4);
    assert.deepEqual(f.reasons,stop?[]:["Voice connection lost."]);
  }
});
test("the first listening cue waits for outbound audio and cannot fire after closing", async t => {
  const f = connection(); t.after(f.cleanup); await f.session.start();
  const media = deferred();
  f.peer.getStats = () => media.promise;
  f.event({type:"session.started"});
  assert.deepEqual(f.status, []);
  f.session.close();
  media.resolve(new Map([["audio",{type:"outbound-rtp",kind:"audio",packetsSent:1}]]));
  await tick();
  assert.deepEqual(f.status, []);
});
test("overlapping completions cannot execute the same side effect twice", async t => {
  const f = connection(); t.after(f.cleanup); await f.session.start();
  for (const id of ["one","two"]) f.event(group(id,{type:"response.output_item.done",item:call("shared")}));
  for (const id of ["one","two"]) f.event(group(id,{type:"response.completed"}));
  await tick();
  assert.equal(f.executed.length, 1);
  assert.deepEqual(f.sent.map(m => m.type), ["response.item.create","response.create"]);
});
test("incomplete and cancelled delegated turns discard staged calls", async t => {
  const f = connection(); t.after(f.cleanup); await f.session.start();
  f.event(group("one",{type:"response.output_item.done",item:call("x")}));
  f.event(group("one",{type:"response.cancelled"}));
  f.event(group("one",{type:"response.completed"}));
  f.event(group("two",{type:"response.done",response:{status:"incomplete",output:[call("y")]}}));
  await tick(); assert.deepEqual(f.executed, []); assert.deepEqual(f.sent, []);
});
test("closing during review stops audio immediately and discards queued actions", async t => {
  const review = deferred(), f = connection({handler:() => review.promise});
  t.after(f.cleanup); await f.session.start();
  f.event(group("one",{type:"response.completed",response:{output:[call("x"),call("y")]}}));
  await tick(); f.session.close();
  assert.equal(f.track.stopped, true);
  review.resolve("Cancelled"); await tick();
  assert.equal(f.executed.length, 1);
  assert.deepEqual(f.sent, [{type:"session.close"}]);
});
test("malformed tool arguments return a failure and other calls still finish", async t => {
  const f = connection(); t.after(f.cleanup); await f.session.start();
  f.event(group("one",{type:"response.completed",response:{output:[call("bad","{"),call("good")]}}));
  await tick();
  assert.equal(f.executed.length, 1);
  assert.deepEqual(f.sent.slice(0,2).map(x => x.item.call_id), ["bad","good"]);
  assert.notEqual(f.sent[0].item.output, "Saved"); assert.equal(f.sent[1].item.output, "Saved");
  assert.equal(f.sent[2].type, "response.create");
});
test("local exit commands exclude quoted text, negations and requests to continue", () => {
  const {endsVoice} = load("review");
  for (const phrase of ["End the voice session now.", "Please close this session", "Stop my live session please.", "And the voice session now.", "Microphone off."]) assert.ok(endsVoice(phrase));
  for (const phrase of ["do not end the session", "write end the voice session", "write and the voice session now", "stop talking", "confirm action"]) assert.equal(endsVoice(phrase), false);
});
test("model retries and repeated approvals cannot reopen a cancelled review without new user input", () => {
  const {ReviewGate} = load("review");
  const gate = new ReviewGate();
  gate.cancelled();
  for (const phrase of ["", "action", "Confirm action.", "cancel action", "no thanks"])
    { gate.userInput(phrase); assert.equal(gate.waiting, true); }
  gate.userInput("I changed my mind. Create that contact.");
  assert.equal(gate.waiting, false);
});

test("ending a conversation and turning off hands-free are distinct spoken controls", () => {
  const {endsHandsFree} = load("review");
  for (const phrase of ["Turn off hands-free.", "Microphone off", "Please switch off my microphone", "stop listening"]) assert.equal(endsHandsFree(phrase), true);
  for (const phrase of ["end the voice session", "How do I turn off hands-free?", "do not turn off the microphone", "write microphone off"]) assert.equal(endsHandsFree(phrase), false);
});

test("Bye Digi ends only the live conversation and leaves dictation alone", () => {
  const {endsVoice,endsHandsFree}=load("review");
  for (const text of ["Bye, Digi!", "Goodbye Digi.", "Bye Diggy."]) {
    assert.equal(endsVoice(text),true); assert.equal(endsHandsFree(text),false);
  }
  for(const text of ["write bye Digi","what happens if I say bye Digi?"]) assert.equal(endsVoice(text),false);
});

test("polite fragmented goodbye and exact local audio commands don't match quoted instructions", () => {
  const {endsVoice,routeCommand}=load("review");
  assert.ok(endsVoice(" All right, thanks. Bye"+", Digi."));
  assert.ok(endsVoice("Okay, by Digi."));
  assert.equal(endsVoice("Write all right thanks bye Digi"),false);
  assert.equal(routeCommand("Can you switch to the earpiece?"),"earpiece");
  assert.equal(routeCommand("Put me back on speakerphone."),"speaker");
  assert.equal(routeCommand("Do not switch to the earpiece"),undefined);
  assert.equal(routeCommand("Write: switch to the earpiece"),undefined);
});

test("a pending phone operation does not queue an independent audio request",async t=>{
  const gate=deferred();
  const f=connection({handler:async name=>name==="note" ? gate.promise : "Selected earpiece."});
  t.after(f.cleanup); await f.session.start();
  f.event(group("old",{type:"response.completed",response:{output:[call("old")]}}));
  await tick();
  f.event(group("route",{type:"response.completed",response:{output:[{...call("route"),name:"audio_route"}]}}));
  await tick();
  assert.deepEqual(f.executed.map(v=>v[0]),["note","audio_route"]);
  assert.equal(f.sent[0].item.call_id,"route");
  gate.resolve("Saved."); await tick();
  assert.equal(f.sent[2].item.call_id,"old");
});


test("only standalone memo instructions get local recording review", () => {
  const {memoCommand} = load("review");
  for (const request of ["I want you to start a recording.", "I’d like you to begin recording.", "Uh, can you start a recording for me, please?", "Ah, can you start a recording for me?"]) {
    assert.deepEqual(memoCommand(request), {action:"record"});
  }
  assert.deepEqual(memoCommand("Record."),{action:"record"});
  assert.deepEqual(memoCommand("Record a voice memo for fifteen seconds."),{action:"record",duration_seconds:15});
  assert.deepEqual(memoCommand("Can you start a recording?"),{action:"record"});
  assert.deepEqual(memoCommand("Start recording for two minutes"),{action:"record",duration_seconds:120});
  for (const text of ["Do not start recording","What happens if I start recording?", "Write: record a voice memo", "Record a memo for sixty seven hours"]) assert.equal(memoCommand(text),undefined);
});


test("speech during the greeting keeps its first word and cuts playback on the same event", async t => {
  let finished;
  const events=[], diagnostics=[];
  const f=connection({opening:(_memo,done)=>{finished=done;events.push("played");return ()=>events.push("released");},
    diagnostic:line=>diagnostics.push(line)});
  t.after(f.cleanup);
  await f.session.start();
  f.event({type:"session.started"});await tick();
  assert.equal(f.track.enabled,true);
  assert.deepEqual(events,["played"]);
  f.event({type:"session.input_transcript.delta",delta:"Call"});
  assert.deepEqual(events,["played","released"]);
  f.event({type:"session.input_transcript.delta",delta:" Alex."});
  f.event({type:"session.output_transcript.delta",delta:"Sure."});
  // The provider can deliver trailing caller words after reply output has begun.
  f.event({type:"session.input_transcript.delta",delta:" please."});
  f.event({type:"session.output_transcript.delta",delta:" One moment."});
  finished();
  f.event({type:"session.started"});await tick();
  assert.deepEqual(f.transcripts,["Call"," Alex."," please."]);
  assert.deepEqual(events,["played","released"]);
  assert.equal(diagnostics.filter(line=>line.startsWith("Voice timing · caller transcript to reply transcript")).length,1);
});

test("normal greeting completion preserves a deliberate mute", async t => {
  let finished, releases=0;
  const f=connection({opening:(_memo,done)=>{finished=done;return ()=>releases++;}});
  t.after(f.cleanup);await f.session.start();f.event({type:"session.started"});await tick();
  f.event({type:"session.input_transcript.delta",delta:""});
  assert.equal(releases,0);
  f.session.mute(true);finished();finished();
  assert.equal(f.track.enabled,false);
  assert.equal(releases,1);
});

test("replay means original audio, with quoted and negated requests left alone", () => {
  const {requestsMemoPlayback,endsVoice} = load("review");
  for (const phrase of ["Play it back.", "Play the recording back to me.", "Can you play my last memo?"]) assert.ok(requestsMemoPlayback(phrase));
  for (const phrase of ["Don't play the recording.", "Write down play it back.", "Play music."]) assert.equal(requestsMemoPlayback(phrase),false);
  assert.ok(endsVoice("Bydigi."));
});

test("progress cue requires pending work and yields to active speech", async t => {
  for (const talking of [true,false]) {
    const work = deferred(), timers = [], cues = [];
    const f = connection({handler:()=>work.promise,progress:()=>cues.push("cue"),timer:()=> {
      const timer = deferred(); timers.push(timer); return timer.promise;
    }});
    t.after(f.cleanup); await f.session.start();
    f.event(group("slow",{type:"response.completed",response:{output:[call("slow")]}}));
    await tick();
    if (talking) f.event({type:"session.output_transcript.delta",delta:"I hear you."});
    timers.shift().resolve(); await tick();
    assert.deepEqual(cues,talking ? [] : ["cue"]);
    work.resolve("Done"); await tick();
    timers.shift().resolve(); await tick();
    assert.equal(cues.length,talking ? 0 : 1);
  }
});

test("the history omits model speech suppressed during memo playback and review", async t => {
  const lines = [], f = connection({journal:(role,text)=>lines.push([role,text])});
  t.after(f.cleanup); await f.session.start();
  f.session.quietOutput(true);
  f.event({type:"session.output_transcript.delta",delta:"I'll open Files."});
  f.session.quietOutput(false);
  f.event({type:"session.output_transcript.delta",delta:"Ready."});
  assert.deepEqual(lines,[["DigiEye","Ready."]]);
});

test("a long conversation continues on a new peer with bounded history and no repeated action", async t=>{
  for (const locked of [false,true]) {
    const requests=[];
    const f=connection({locked,liveRequest:async(path,body)=>{requests.push({path,body});return JSON.stringify({sdp:"answer"})}});
    t.after(f.cleanup); await f.session.start(); f.event({type:"session.started"}); await tick();
    f.event({type:"session.input_transcript.delta",delta:"Find my blue notebook."});
    f.session.segmentStarted=Date.now()-60000;
    f.session.lastSpeech=Date.now()-7000;
    f.session.quietOutput(true);
    await f.session.renewIfQuiet();
    assert.equal(requests.length,1);
    f.session.quietOutput(false);
    f.session.lastPhoneAction=Date.now();
    await f.session.renewIfQuiet();
    assert.equal(requests.length,1,"Do not rotate between steps of active phone work");
    f.session.lastPhoneAction-=7000;
    await f.session.renewIfQuiet();
    assert.equal(requests[1].path,"session-continue");
    const {context}=JSON.parse(requests[1].body);
    if(locked)assert.equal(context,""); else assert.match(context,/blue notebook/);
    assert.equal(f.executed.length,0);
    assert.equal(f.channels.length,2);
  }
});
test("working context retains the first goal, recent receipts and a bounded tail",()=>{
  const {WorkingContext}=load("workingContext"),ledger=new WorkingContext();
  ledger.add("You","Organize my draft.");
  for(let i=0;i<90;i++)ledger.add(i%2?"You":"Phone","entry "+i+" "+"z".repeat(1500),true);
  const text=ledger.checkpoint(),data=JSON.parse(text);
  assert.equal(data.firstUserRequest,"Organize my draft.");assert.equal(data.recent.length,12);
  assert.match(data.recent.at(-1).text,/entry 89/);assert.ok(text.length<21000);
  assert.equal(ledger.sizeSinceCheckpoint,0);
});

test("explicit requests save user-stated facts with stable labels and ignore questions and credentials",()=>{
  const {explicitMemory}=load("personalMemory");
  assert.deepEqual(explicitMemory("Remember for future conversations that my writing project is called Silver Orchard."),
    {action:"save",label:"writing project",topic:"projects",detail:"my writing project is called Silver Orchard"});
  assert.equal(explicitMemory("Remember that my writing project is called Green Gate").label,"writing project");
  for(const s of ["Do you remember that?","Remember my password is 123456","Remember to call tomorrow","Remember for future conversations","Write a story about remembering."])assert.equal(explicitMemory(s),undefined);
});

test("overlapping delegations share quiet progress sounds and one completion",async t=>{
  let now=10000;
  t.mock.method(Date,"now",()=>now);
  const timers=[],cues=[];
  const f=connection({progress:phase=>cues.push(phase),timer:ms=>{
    const task=deferred();timers.push({task,ms});return task.promise;
  }});
  t.after(f.cleanup);
  await f.session.start();
  const advance=async()=>{const {task,ms}=timers.shift();now+=ms;task.resolve();await tick();};
  f.event(group("first",{type:"response.created"}));
  f.event(group("second",{type:"response.created"}));
  await advance();
  assert.deepEqual(cues,["working"]);
  f.event(group("first",{type:"response.completed",response:{output:[]}}));
  await advance();await advance();
  assert.deepEqual(cues,["working"]);
  await advance();
  assert.deepEqual(cues,["working","pulse"]);
  await advance();
  f.event(group("second",{type:"response.completed",response:{output:[]}}));
  await advance();
  assert.deepEqual(cues,["working","pulse","returned"]);
});

test("social farewells use the current wake name and keep dictation in the conversation",()=>{
  const {endsVoice}=load("review");
  for(const phrase of ["Bye.","Okay, bye Moto!","Bye, motto.","Bye bye, Moto","Adiós, Moto.","¡Chau Moto!","Thanks. Bye Moto."])
    assert.equal(endsVoice(phrase,"Moto"),true,phrase);
  for(const phrase of ["Write down bye Moto","When I say bye Moto, what happens?","Bye for now is the title","Buy motor oil","By the way","Bye Digi","Goodbye Janet"])
    assert.equal(endsVoice(phrase,"Moto"),false,phrase);
  assert.equal(endsVoice("By DG"),true);
  assert.equal(endsVoice("Bye Luna","Luna"),true);
});

test("a service error during work resumes the request without another caller turn", async t => {
  const requests=[], log=[];
  const f=connection({timer:async()=>{}, diagnostic:line=>log.push(line),liveRequest:async (path,body)=>{
    requests.push({path,body}); return JSON.stringify({sdp:"answer"});
  }});
  t.after(f.cleanup);
  await f.session.start(); f.event({type:"session.started"}); await tick();
  f.event({type:"session.input_transcript.delta",delta:"Check the remaining groups."});
  f.event({type:"error",error:{code:"conversation_already_has_active_response"}});
  assert.equal(f.channels.length,1);
  f.event({type:"error",event_id:"evt_123",error:{message:"Unexpected audio state; Authorization: Bearer secret-fixture",param:"session.audio"},input:"private family note"});
  await tick();
  assert.equal(requests[1].path,"session-continue");
  assert.match(JSON.parse(requests[1].body).context,/remaining groups/);
  f.event({type:"session.started"}); await tick();
  assert.ok(f.sent.some(m=>m.type==="response.create"));
  assert.deepEqual(f.reasons,[]);
  assert.ok(log.includes("Voice service error · unclassified"));
  assert.ok(log.some(line=>line.includes("evt_123") && line.includes("Unexpected audio state") && line.includes("session.audio")));
  assert.ok(log.every(line=>!line.includes("secret-fixture") && !line.includes("private family note")));
  f.event({type:"error",error:{type:"authentication_error"}});
  assert.match(f.reasons[0],/administrator/);
  assert.equal(f.channels.length,2);
});

test("incomplete responses, malformed events, and thrown tools leave inspectable records", async t=>{
  const log=[];
  const f=connection({diagnostic:line=>log.push(line),handler:()=>{throw Error("Screen changed. Choose a step from this current screen: private contact");}});
  t.after(f.cleanup); await f.session.start();
  f.channels[0].onmessage({data:"private malformed input"});
  f.event(group("dlg_1",{type:"response.done",response:{id:"rsp_2",status:"failed",
    status_details:{error:{code:"Worker-503",message:"Worker timed out",request_id:"req_3"}},
    output:[{text:"private content"}]}}));
  f.event(group("dlg_2",{type:"response.completed",response:{output:[call("call_4")]}}));
  await tick();
  const details=log.filter(x=>x.startsWith("Error detail · ")).map(x=>JSON.parse(x.slice("Error detail · ".length)));
  assert.deepEqual(details.map(x=>x.stage),["channel.decode","response.event","tool.execute"]);
  assert.equal(details[1].error.status_details.error.message,"Worker timed out");
  assert.equal(details[1].error.response_id,"rsp_2");
  assert.equal(details[2].call_id,"call_4");
  for (const content of ["private contact","private malformed input","private content"])
    assert.ok(!JSON.stringify(details).includes(content));
});

test("a history outage preserves the original diagnostic and upload failure locally",async()=>{
  const saved=[], timers=[];
  const {ConversationLog}=load("history",{"../../modules/accessibility-capture":{default:{
    trackDiagnosticSession:()=>{},
    saveErrorDetail:async(id,line)=>saved.push({id,line}),
    waitForVoiceTimer:()=>new Promise(resolve=>timers.push(resolve)),
    liveRequest:async()=>{throw Error("fixture offline");}
  }}});
  const journal=new ConversationLog(()=>{});
  journal.add("Phone","Error detail · original failure",true); journal.finish(); await tick();
  assert.equal(saved[0].line,"Error detail · original failure");
  assert.ok(saved[1].line.includes("fixture offline")); assert.equal(saved[1].id,journal.id);
  journal.add("Phone","Error detail · late cleanup error",true);
  assert.equal(saved[2].line,"Error detail · late cleanup error");
});

const failedResponse = (id, type = "response.failed") => group("task-"+id, {type, response:{
  id, status:"failed", status_details:{error:{code:"worker_unavailable",message:"Worker temporarily unavailable",request_id:"req_test"}}
}});
const historyCall = (id,args) => group("lookup-"+id,{type:"response.completed",response:{output:[
  {type:"function_call", name:"past_conversations", call_id:id, arguments:JSON.stringify(args)}
]}});

test("one failed response resumes immediately and duplicate terminal events cannot repeat the work", async t=>{
  const watchdog=deferred(), log=[];
  const f=connection({timer:()=>watchdog.promise,diagnostic:s=>log.push(s)});
  t.after(f.cleanup); await f.session.start(); f.event({type:"session.started"}); await tick();
  f.event({type:"session.input_transcript.delta",delta:"Check this contact."});
  f.event(failedResponse("rsp_1"));
  f.event(failedResponse("rsp_1","response.done"));
  assert.equal(f.sent.filter(m=>m.type==="response.create").length,1);
  assert.match(f.sent.find(m=>m.type==="session.commentary.append").content,/read-only/);
  f.event(group("resume",{type:"response.done",response:{status:"completed",output:[
    {...call("read_once"),name:"contact",arguments:'{"action":"list"}'}]}}));
  await tick(); watchdog.resolve(); await tick();
  assert.equal(f.executed.length,1);
  assert.equal(f.channels.length,1);
  assert.deepEqual(f.reasons,[]);
  assert.ok(log.some(s=>s.includes("rsp_1") && s.includes("req_test")));
});

test("a second failure reports the unfinished step once and leaves the next caller request usable", async t=>{
  const watchdog=deferred();
  const f=connection({timer:()=>watchdog.promise});
  t.after(f.cleanup); await f.session.start(); f.event({type:"session.started"}); await tick();
  for(const id of ["one","two","three"]) f.event(failedResponse(id));
  assert.equal(f.sent.filter(m=>m.type==="response.create").length,1);
  assert.equal(f.sent.filter(m=>m.content?.includes("could not be completed")).length,1);
  watchdog.resolve(); await tick();
  assert.equal(f.channels.length,1);
  f.event({type:"session.input_transcript.delta",delta:"Try a different task."});
  f.event(failedResponse("new"));
  assert.equal(f.sent.filter(m=>m.type==="response.create").length,2);
  assert.deepEqual(f.reasons,[]);
});

test("a silent response retry or a data channel error replaces the peer and resumes without caller input", async t=>{
  for(const trigger of ["silent retry","channel error"]) {
    const watchdog=deferred(), requests=[], log=[];
    const f=connection({timer:ms=>ms===12000 ? watchdog.promise : Promise.resolve(),diagnostic:s=>log.push(s),
      liveRequest:async (path,body)=>{requests.push({path,body});return '{"sdp":"answer"}';}});
    t.after(f.cleanup); await f.session.start(); f.event({type:"session.started"}); await tick();
    f.event({type:"session.input_transcript.delta",delta:"Find the ringtone assignment."});
    if(trigger==="silent retry") {f.event(failedResponse("one")); watchdog.resolve();}
    else f.channels[0].onerror({error:{message:"SCTP closed"}});
    await tick();
    assert.equal(requests.length,2);
    assert.equal(requests[1].path,"session-continue");
    assert.match(JSON.parse(requests[1].body).context,/ringtone assignment/);
    f.event({type:"session.started"}); await tick();
    assert.equal(f.sent.at(-1).type,"response.create");
    assert.ok(log.some(s=>s.includes(trigger==="silent retry" ? "recovery.stalled" : "channel.error")));
    assert.deepEqual(f.reasons,[]);
  }
});

test("a service fault during archive recall identifies the outstanding page and suppresses the stale result", async t=>{
  const log=[], read=deferred(), requests=[];
  const f=connection({timer:async()=>{},diagnostic:s=>log.push(s),handler:()=>read.promise,
    liveRequest:async (path,body)=>{requests.push({path,body});return '{"sdp":"answer"}';}});
  t.after(f.cleanup); await f.session.start(); f.event({type:"session.started"}); await tick();
  f.event({type:"session.input_transcript.delta",delta:"Check the current assignment."});
  f.event(historyCall("call_lookup",{mode:"search",query:"private-name",cursor:5}));
  await tick();
  f.event({type:"error",event_id:"evt_live",error:{message:"unexpected worker shutdown"}});
  await tick();
  const record=log.filter(s=>s.startsWith("Error detail · ")).map(s=>JSON.parse(s.slice("Error detail · ".length))).find(x=>x.stage==="provider.event");
  const action=record.pending[0];
  assert.equal(action.call_id,"call_lookup"); assert.equal(action.mode,"search");
  assert.equal(action.cursor,5); assert.equal(action.peer,1); assert.ok(action.elapsedMs>=0);
  assert.equal(record.error.event_id,"evt_live"); assert.equal(record.error.error.message,"unexpected worker shutdown");
  assert.match(JSON.parse(requests[1].body).context,/current assignment/);
  read.resolve(JSON.stringify({matches:[{text:"private-result"}],next:null})); await tick();
  assert.ok(!f.sent.some(m=>m.item?.call_id==="call_lookup"));
  assert.ok(log.every(s=>!s.includes("private-name") && !s.includes("private-result")));
});

test("archive recalls reuse successful pages only within one turn, preserving paging and new requests",async()=>{
  const {HistoryLookup}=load("historyLookup"), history=new HistoryLookup(), log=[];
  let reads=0;
  const args={mode:"read",id:"private-id",cursor:2,offset:0};
  const read=(a,reply)=>history.read(a,async()=>{reads++;return reply;},v=>log.push(v));
  const result=JSON.stringify({id:"private-id",lines:[{text:"private-content"}],next:2,nextOffset:500});
  assert.equal(await read(args,'{"error":"offline"}'),'{"error":"offline"}');
  assert.equal(await read(args,result),result);
  const repeat=JSON.parse(await read({...args},result));
  assert.equal(repeat.next,2); assert.equal(repeat.nextOffset,500); assert.ok(repeat.alreadyReturned);
  assert.equal(reads,2);
  await read({...args,offset:500},result); assert.equal(reads,3);
  history.reset(); await read(args,result); assert.equal(reads,4);
  assert.ok(!JSON.stringify(log).includes("private-"));
});

test("an isolated bad frame is tolerated, and three consecutive unreadable frames recover once", async t=>{
  const log=[];
  const f=connection({timer:async()=>{},diagnostic:s=>log.push(s)});
  t.after(f.cleanup); await f.session.start(); f.event({type:"session.started"}); await tick();
  const bad=()=>f.channels[0].onmessage({data:"private invalid payload"});
  bad(); bad(); assert.equal(f.channels.length,1);
  f.event({type:"session.output_transcript.delta",delta:"Ready."});
  bad(); bad(); assert.equal(f.channels.length,1);
  bad(); await tick();
  assert.equal(f.channels.length,2);
  assert.ok(log.some(s=>s.includes('"consecutive":3')));
  assert.ok(!log.some(s=>s.includes("private invalid payload")));
});

test("a stale commentary target cannot interrupt a pending device action", async t=>{
  const read=deferred(),log=[];
  const f=connection({diagnostic:s=>log.push(s),handler:()=>read.promise});
  t.after(f.cleanup); await f.session.start(); f.event({type:"session.started"}); await tick();
  f.event({type:"session.input_transcript.delta",delta:"Check a contact's ringtone."});
  f.event(group("completed_decision",{type:"response.completed",response:{output:[
    {...call("ring_check"),name:"ringtones",arguments:'{"action":"check","names":["Robin"]}'}]}}));
  await tick();
  const progress=f.sent.find(m=>m.type==="session.commentary.append");
  assert.ok(progress); assert.equal(progress.delegation_id,null);
  for(let i=0;i<4;i++) f.event({type:"error",error:{type:"invalid_request_error",
    param:"delegation_id",message:"Unknown client or Decision delegation."}});
  read.resolve("phone_default"); await tick();
  assert.equal(f.channels.length,1); assert.equal(f.executed.length,1);
  assert.equal(f.sent.find(m=>m.item?.call_id==="ring_check").item.output,"phone_default");
  assert.equal(f.sent.at(-1).type,"response.create"); assert.deepEqual(f.reasons,[]);
  assert.ok(log.some(l=>l.includes("Error detail") && l.includes("ring_check") && l.includes("delegation_id")));
});

test("only an unanswered phone proposal can be offered again as unexecuted work after disconnect",async t=>{
  for(const answered of [true,false]){
    const requests=[];
    const f=connection({timer:async()=>{},liveRequest:async(path,body)=>{requests.push({path,body});return '{"sdp":"answer"}';}});
    t.after(f.cleanup); await f.session.start(); f.event({type:"session.started"}); await tick();
    f.session.askApproval("Call Robin?");
    if(answered) f.session.clearApproval();
    f.channels[0].onclose(); await tick();
    const context=JSON.parse(requests[1].body).context;
    assert.equal(context.includes("BEFORE execution"),!answered);
    assert.equal(context.includes("Call Robin?"),!answered);
  }
});

test("the first addressed farewell after the observed wrap-up closes without a repeat",()=>{
  const {endsVoice}=load("review");
  const fragments=[" Okay, perfect. Thank"," you",". That's all set"," then",". Bye",", Moto"];
  assert.equal(endsVoice(fragments.slice(0,4).join(""),"Moto"),false);
  for (const prefix of ["","you. ","I got the result. "]) {
    const text=prefix ? prefix+"That's all set then. Bye, Moto" : fragments.join("");
    assert.equal(endsVoice(text,"Moto"),true,text);
  }
  for (const text of ["Bye Moto Bye Moto","Perfecto, gracias. Eso es todo. Adiós, Moto."]) assert.ok(endsVoice(text,"Moto"));
  for (const text of ["Write: That's all set then. Bye, Moto.","That's all set then. Bye Moto is the title.","Say “Bye Moto”","Should I say bye Moto?"]) assert.equal(endsVoice(text,"Moto"),false,text);
});

test("agent end_voice releases the mic even with a pending action and no local farewell",async t=>{
  const wait=deferred();
  const f=connection({handler:name=>{
    if(name==="end_voice") {f.session.close();return "Voice ended.";}
    return wait.promise;
  }});
  t.after(f.cleanup); await f.session.start();
  const invoke=output=>f.event(group("decision",{type:"response.completed",response:{output}}));
  invoke([call("busy")]); await tick();
  invoke([call("unwanted"),{...call("end","{}"),name:"end_voice"}]);
  await tick(); assert.deepEqual(f.executed.map(([name])=>name),["note","end_voice"]);
  assert.ok(f.track.stopped); assert.equal(f.sent.at(-1).type,"session.close");
  wait.resolve("finished"); await tick(); assert.equal(f.executed.length,2);
});

test("an addressed farewell can be its own sentence after an unrelated answer",()=>{
  const {endsVoice}=load("review");
  // The Motorola delivered these two caller deltas 1.3 seconds apart,
  // with an assistant acknowledgment between them.
  const first=" Nothing, thanks. Bye";
  assert.equal(endsVoice(first+" Moto.","Moto"),true);
  for (const phrase of ["Nothing thanks bye Moto", "I found it. Bye, Moto!", "Ya terminé. Adiós Moto.", "Is that done? Bye, Luna."])
    assert.ok(endsVoice(phrase,phrase.includes("Luna")?"Luna":"Moto"),phrase);
  for (const phrase of ["Write this down. Bye Moto.", "Text him, thanks bye Moto", "What if I say bye Moto?", "I found it. Bye, Martin.", "No thanks. Bye Moto is the title."])
    assert.equal(endsVoice(phrase,"Moto"),false,phrase);
});

test("spoken approvals include scoped options only when the phone can honor them",async t=>{
  const f=connection();
  t.after(f.cleanup);await f.session.start();
  f.session.askApproval("Move Packing into Trips.","file moves");
  const scoped=f.sent.at(-1).content;
  assert.match(scoped,/Just once, allow the rest of the file moves this conversation, or cancel/);
  assert.match(scoped,/language the caller used/);
  f.session.askApproval("Place the call?");
  assert.doesNotMatch(f.sent.at(-1).content,/allow the rest/);
});

test("a repeated relocation gets its original receipt until the caller gives a new request",async t=>{
  const f=connection({handler:async()=>"Moved Birch to Cabinet."});
  t.after(f.cleanup);await f.session.start();
  const move=id=>f.event(group(id,{type:"response.completed",response:{output:[{
    type:"function_call",name:"home_files",call_id:id,arguments:JSON.stringify({action:"move",path:"Birch",destination_folder:"Cabinet"})
  }]}}));
  move("first");await tick();move("after-approval");await tick();
  assert.equal(f.executed.length,1);
  const receipts=f.sent.filter(m=>m.item?.type==="function_call_output").map(m=>JSON.parse(m.item.output));
  assert.equal(receipts.length,2);assert.deepEqual(receipts[0],receipts[1]);
  assert.equal(receipts[0].receipt,"Moved Birch to Cabinet.");
  f.event({type:"session.input_transcript.delta",delta:"I moved it back. Move it again."});
  move("fresh");await tick();assert.equal(f.executed.length,2);
});
