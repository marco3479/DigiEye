// A transport control for diagnosing Android failures. Uses real speech and the application's
// note executor. The device storage boundary here is an isolated notebook in memory.
import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { mkdtempSync, readFileSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { createRequire } from "node:module";
import { setTimeout as delay } from "node:timers/promises";
import load from "./modules.cjs";
import { voiceConfig } from "../../server/voice-config.mjs";
const require = createRequire(new URL("../../server/package.json", import.meta.url));
const WebSocket = require("ws");
const { ToolCalls } = load("toolCalls");
const calls = new ToolCalls();
let notebook = "{}";
const { runTool } = load("actions", {
  "react-native": { PermissionsAndroid:{} },
  "../../modules/accessibility-capture": { default:{
    readNotes: async () => notebook, saveNotes: async value => { notebook = value; },
  } },
});
function speech(text) {
  const dir = mkdtempSync(join(tmpdir(), "digieye-speech-"));
  try {
    const aiff = join(dir,"input.aiff"), wave = join(dir,"input.wav");
    execFileSync("say", ["-v","Samantha","-r","155","-o",aiff,text]);
    execFileSync("afconvert", ["-f","WAVE","-d","LEI16@24000","-c","1",aiff,wave]);
    const bytes = readFileSync(wave);
    for (let pos = 12; pos + 8 <= bytes.length;) {
      const length = bytes.readUInt32LE(pos + 4);
      if (bytes.toString("ascii", pos, pos + 4) === "data") return bytes.subarray(pos+8,pos+8+length);
      pos += 8 + length + (length % 2);
    }
    throw Error("No PCM in speech fixture");
  } finally { rmSync(dir, { recursive:true, force:true }); }
}
const turns = [
  speech("Create a new note titled Weekend Plans. Write these exact words. Bring fresh bread."),
  speech("In my current note replace the word bread with the word milk."),
  speech("Read my current note to me out loud."),
];
const expected = ["bring fresh bread","bring fresh milk"];
const norm = s => s.toLowerCase().replace(/[^a-z0-9 ]/g,"").trim();
let audio = Buffer.alloc(0), spoken = "", outputBytes = 0, failure, started = false, finalized = false;
let clock, processing = Promise.resolve();
const socket = new WebSocket("wss://api.openai.com/v1/live/sessions", {
  headers:{Authorization:"Bearer " + process.env.OPENAI_API_KEY}, handshakeTimeout:10000,
});
const send = event => socket.send(JSON.stringify(event));
socket.on("error", err => { failure = err; });
socket.on("close", () => { if (!finalized) failure ??= Error("Voice service closed unexpectedly"); });
socket.on("open", () => send({type:"session.start", session:{...voiceConfig, audio:{format:{type:"audio/pcm",rate:24000}}}}));
socket.on("message", raw => {
  const m = JSON.parse(raw);
  if (m.type === "error") failure = Error("Live API: " + (m.error?.code ?? "error"));
  if (m.type === "session.closed") { finalized = true; socket.close(); }
  if (m.type === "session.output_transcript.delta") spoken += m.delta;
  if (m.type === "session.output_audio.delta") outputBytes += Buffer.from(m.delta,"base64").length;
  if (m.type === "session.started") {
    started = true;
    clock = setInterval(() => {
      if (socket.readyState !== WebSocket.OPEN) return;
      const frame = Buffer.alloc(4800);
      audio.copy(frame,0,0,4800);
      audio = audio.subarray(4800);
      send({type:"session.input_audio.append",audio:frame.toString("base64")});
    },100);
  }
  const items = calls.collect(m);
  if (items.length) processing = processing.then(async () => {
    for (const item of items) {
      assert.equal(item.name, "note", "Unexpected tool for a synthetic document request");
      const result = await runTool(item.name, JSON.parse(item.arguments), () => true, async () => { throw Error("Unexpected recording"); });
      send({type:"response.item.create",item:{type:"function_call_output",call_id:item.call_id,output:result}});
    }
    send({type:"response.create"});
  }).catch(err => { failure = err; });
});
async function until(check, label, timeout=30000) {
  const end = Date.now() + timeout;
  while (!check()) {
    if (failure) throw failure;
    if (Date.now() >= end) throw Error(label + ". Device fixture: " + notebook + ". Audible reply: " + spoken);
    await delay(100);
  }
}
try {
  await until(() => started,"Session startup",15000);
  for (let i=0; i<turns.length; i++) {
    spoken = ""; outputBytes = 0;
    audio = Buffer.concat([Buffer.alloc(24000),turns[i]]);
    if (i < 2) {
      await until(() => {
        const book = JSON.parse(notebook), note = book.notes?.[book.selected];
        return note && norm(note.title) === "weekend plans" && norm(note.paragraphs.join(" ")) === expected[i];
      }, "Spoken task " + (i+1) + " did not reach the correct note state");
      await delay(2500);
    } else {
      await until(() => /bring fresh milk/i.test(spoken) && outputBytes > 2000, "Missing spoken readback");
    }
  }
  console.log("PASS: live PCM create, correct and readback. Verified stored words, output audio and its transcript.");
} finally {
  clearInterval(clock);
  if (started && socket.readyState === WebSocket.OPEN) {
    send({type:"session.close"});
    try { await until(() => finalized,"Session closure",10000); } finally { socket.terminate(); }
  } else socket.terminate();
}
