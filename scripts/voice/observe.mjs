// Loaded only by the isolated synthetic-test backend. Fault injection is restricted to this disposable backend and its synthetic sessions.
import "./provider-fixture.mjs";
import { appendFileSync, writeFileSync, existsSync, unlinkSync } from "node:fs";
import { createRequire } from "node:module";
const requireServer = createRequire(new URL("../../server/package.json", import.meta.url));
const WebSocket = requireServer("ws");
const log = process.env.DIGIEYE_TEST_EVENT_LOG;
if (!log) throw Error("Missing test trace location");
writeFileSync(log, "", {mode:0o600});
let count = 0;
function attach(id) {
  const session = ++count;
  const record = (type, data) => appendFileSync(log, JSON.stringify({at:Date.now(),session,type,data}) + "\n");
  record("session.opened", null);
  if (!id) { record("observer.error","No session ID in response"); return; }
  const socket = new WebSocket("wss://api.openai.com/v1/live/sessions/" + encodeURIComponent(id) + "/attach", {
    headers:{ Authorization:"Bearer " + process.env.OPENAI_API_KEY }, handshakeTimeout:8000,
  });
  const deadline = setTimeout(() => socket.terminate(), 660000);
  const faults = setInterval(() => {
    if (socket.readyState !== WebSocket.OPEN || session !== count || !existsSync(log + ".drop")) return;
    unlinkSync(log + ".drop");
    record("fixture.disconnect",null);
    socket.send(JSON.stringify({type:"session.close"}));
  }, 300);
  socket.on("close", code => { clearInterval(faults); clearTimeout(deadline); record("observer.closed",code); });
  socket.on("error", () => record("observer.error","Could not attach to synthetic session"));
  socket.on("message", raw => {
    const m = JSON.parse(raw);
    if (m.type === "session.started") record(m.type,null);
    if (m.type === "error" || m.type === "session.closed") record(m.type,m.error?.code ?? m.reason?.code ?? null);
    if (["session.input_transcript.delta","session.output_transcript.delta"].includes(m.type)) record(m.type,m.delta);
    if (m.type === "response.event" && m.event?.type === "response.output_item.done" && m.event.item?.type === "function_call") {
      record("tool.call",{name:m.event.item.name,args:m.event.item.arguments});
    }
    if (m.type === "session.closed") socket.close();
  });
}
const original = globalThis.fetch;
globalThis.fetch = async (...args) => {
  if (process.env.DIGIEYE_TEST_SILENT_OPENING === "1" && args[0] === "https://api.openai.com/v1/live/sessions") {
    const request = JSON.parse(args[1].body);
    request.session.wake_policy = {type:"speech"};
    request.session.input[0].content[0].text += " For this test, the phone plays that greeting. Stay silent until the caller speaks.";
    args[1] = {...args[1],body:JSON.stringify(request)};
  }
  if (args[0] === "https://api.openai.com/v1/live/sessions" && existsSync(log + ".offline"))
    return new Response("Synthetic voice outage", {status:503});
  const response = await original(...args);
  if (args[0] === "https://api.openai.com/v1/live/sessions" && response.ok) {
    const data = await response.clone().json();
    attach(data.session?.id ?? data.id);
  }
  return response;
};
