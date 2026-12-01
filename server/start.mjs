import {recordError} from "./diagnostics.mjs";
import {voiceRequest} from "./voice-request.mjs";
import http from "node:http";
import { timingSafeEqual } from "node:crypto";
import { deviceToken, origin, port } from "./device.mjs";
import { beginConnection, completeConnection, providerAction } from "./providers.mjs";
import { codingJob } from "./work.mjs";

const key = process.env.OPENAI_API_KEY;
if (!key) throw new Error("The backend needs OPENAI_API_KEY.");
const token = Buffer.from("Bearer " + deviceToken());
const headers = { Authorization: "Bearer " + key };
async function body(req, limit) {
  const chunks = [];
  let length = 0;
  for await (const chunk of req) {
    length += chunk.length;
    if (length > limit) throw new RangeError("Request too large.");
    chunks.push(chunk);
  }
  return Buffer.concat(chunks);
}
import {scriptStep} from "./phone-scripts.mjs";
import {openHistory} from "./companion.mjs";
const history = openHistory(handleRequest);
async function handleRequest(req, res) {
  function reply(status, value) {
    res.writeHead(status, { "Content-Type": "application/json", "Cache-Control": "no-store" });
    res.end(JSON.stringify(value));
  }
  const url = new URL(req.url, origin);
  if (req.method === "GET" && ["/oauth/google", "/oauth/gmail", "/oauth/x"].includes(url.pathname)) {
    try { await completeConnection(url); return reply(200, { result: "Account connected. Return to DigiEye." }); }
    catch (error) { recordError("oauth.callback",error); return reply(400, { error: "Account connection failed. Start authorization again." }); }
  }
  const auth = Buffer.from(req.headers.authorization ?? "");
  if (auth.length !== token.length || !timingSafeEqual(auth, token)) return reply(401, { error: "Pair this device first." });
  if (req.method !== "POST") return reply(405, { error: "Use POST." });
  try {
    if (req.url === "/script") {
      try {return reply(200,await scriptStep(JSON.parse(await body(req,128000))));}
      catch(error) {recordError("script.step",error);return reply(400,{error:error.message});}
    }
    if (req.url === "/history") {
      try { return reply(200, history.phone(JSON.parse(await body(req, 512000)))); }
      catch (error) { recordError("history.update",error); return reply(400, {error:"Could not update conversation history or pair the companion."}); }
    }
    if (req.url === "/connect" || req.url === "/provider") {
      const input = JSON.parse(await body(req, 1000000));
      try { return reply(200, req.url === "/connect" ? await beginConnection(input.service) : await providerAction(input.action, input)); }
      catch (error) { recordError("provider.action",error); return reply(400, { error: error.message }); }
    }
    if (req.url === "/coding") return reply(200, await codingJob(JSON.parse(await body(req, 24000)), headers));
    return await voiceRequest({path:req.url, contentType:req.headers["content-type"],phoneTools:Number(req.headers["x-digieye-phone-tools"] ?? 4),
      read:limit=>body(req,limit), headers, name:history.assistantName().active}, reply);
  } catch (e) { recordError("backend.request",e); return reply(e instanceof RangeError ? 413 : e instanceof SyntaxError ? 400 : 502, { error: "Could not complete the request." }); }
}
const server = http.createServer(handleRequest);
server.listen(port, "127.0.0.1", () => console.log("DigiEye is listening on loopback port " + port + "."));
