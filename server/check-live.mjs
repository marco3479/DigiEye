import WebSocket from "ws";
import { providerError } from "./provider-error.mjs";

const key = process.env.OPENAI_API_KEY;
if (!key) throw new Error("DigiEye server needs OPENAI_API_KEY.");
const socket = new WebSocket("wss://api.openai.com/v1/live/sessions", {
  headers: { Authorization: `Bearer ${key}` },
  handshakeTimeout: 10_000,
});
let started = false;
let completed = false;
const timeout = setTimeout(() => {
  console.error("Timed out waiting for GPT-Live.");
  socket.terminate();
}, 20_000);

socket.on("open", () => {
  socket.send(JSON.stringify({
    type: "session.start",
    session: {
      model: "gpt-live-1.1",
      instructions: "Wait silently for the caller.",
      audio: { format: { type: "audio/pcm", rate: 24000 }, output: { voice: "marin" } },
      delegation: { type: "client" },
    },
  }));
});

socket.on("message", (data) => {
  const event = JSON.parse(data.toString());
  if (event.type === "session.started" && !started) {
    started = true;
    socket.send(JSON.stringify({ type: "session.close" }));
  } else if (event.type === "session.closed") {
    completed = started;
    socket.close();
  } else if (event.type === "error") {
    const code = event.error?.code;
    console.error("GPT-Live rejected the session request.", code ?? "");
    if (providerError(0, code).code === "quota_exhausted") process.exitCode = 2;
    socket.close();
  }
});

socket.on("error", (error) => console.error("GPT-Live connection failed.", error.message));
socket.on("close", () => {
  clearTimeout(timeout);
  if (completed) console.log("GPT-Live session opened and closed successfully.");
  else {
    console.error("GPT-Live session lifecycle check did not complete.");
    process.exitCode ??= 1;
  }
});
