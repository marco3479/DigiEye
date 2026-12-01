// Loaded exclusively in the disposable test backend, before its provider modules.
// Voice sessions, readback synthesis and audio transcription go upstream. All provider effects
// are recorded locally without request headers or account credentials.
import { appendFileSync, realpathSync, writeFileSync } from "node:fs";
import { dirname, join, relative } from "node:path";
import { tmpdir } from "node:os";

const dir = realpathSync(dirname(process.env.DIGIEYE_TEST_TOKEN_FILE));
if (!/^digieye-voice[.][^/]+\/server$/.test(relative(realpathSync(tmpdir()), dir))) {
  throw Error("Provider fixtures require the disposable DigiEye test backend");
}
for (const service of ["google", "x"]) {
  process.env["DIGIEYE_" + service.toUpperCase() + "_CLIENT_ID"] = "fixture";
  writeFileSync(join(dir, ".env.oauth-" + service), JSON.stringify({
    access_token: "fixture", expires_at: Date.now() + 3600000,
  }), { mode: 0o600, flag: "wx" });
}
const ledger = join(dir, "provider-events.jsonl");
writeFileSync(ledger, "", {mode: 0o600});
const upstream = globalThis.fetch;
globalThis.fetch = async (url, options = {}) => {
  const {origin, pathname} = new URL(url);
  if (!options.method && (
    (origin === "https://geocoding-api.open-meteo.com" && pathname === "/v1/search") ||
    (origin === "https://api.open-meteo.com" && pathname === "/v1/forecast")
  )) return upstream(url, options);
  if (origin === "https://api.openai.com" && ["/v1/live/sessions", "/v1/audio/transcriptions", "/v1/audio/speech"].includes(pathname)) {
    return upstream(url, options);
  }
  const payload = options.body ? JSON.parse(options.body) : undefined;
  appendFileSync(ledger, JSON.stringify({pathname, method: options.method ?? "GET", payload}) + "\n");
  if (origin === "https://docs.googleapis.com") {
    if (pathname === "/v1/documents") return Response.json({documentId: "fixture-document"});
    if (pathname === "/v1/documents/fixture-document:batchUpdate") return Response.json({});
  }
  if (origin === "https://api.x.com") {
    if (pathname === "/2/users/me") return Response.json({data: {id: "fixture-reader"}});
    if (pathname === "/2/users/fixture-reader/mentions") return Response.json({
      data: [{id: "472", author_id: "7", text: "The lighthouse opens Monday."}],
      includes: {users: [{id: "7", username: "Robin"}]},
    });
  }
  if (origin === "https://api.openai.com") {
    if (pathname === "/v1/responses" && payload.tools?.some(t=>t.type==="web_search")) {
      // Keep a public lookup in flight so the caller can interrupt the live voice.
      await new Promise(resolve=>setTimeout(resolve,18000));
      appendFileSync(ledger, JSON.stringify({pathname:"/fixture/web-search-ready", at:Date.now()}) + "\n");
      return Response.json({output:[{type:"message",content:[{type:"output_text",text:"The city museum reopened today, reports the Gazette.",
        annotations:[{type:"url_citation",title:"Gazette",url:"https://example.org/museum"}]}]}]});
    }
    const job = "/v1/agents/sessions";
    if (pathname === job && options.method === "POST") return Response.json({id: "fixture-job"});
    if (pathname === job + "/fixture-job") return Response.json({status: "completed"});
    if (pathname === job + "/fixture-job/turns") return Response.json({data: [{id: "turn", status: "completed"}]});
    if (pathname === job + "/fixture-job/turns/turn/items") return Response.json({data: [{
      role: "assistant", type: "message", phase: "final_answer",
      content: [{type: "output_text", text: "The test result phrase is purple lantern."}],
    }]});
  }
  return Response.json({error: "Unknown test fixture request"}, {status: 404});
};
