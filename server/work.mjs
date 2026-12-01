import {upstreamError} from "./diagnostics.mjs";
import { readFile, writeFile, rename } from "node:fs/promises";
const jobFile = new URL(".env.coding-job", import.meta.url);
let submitting = false;
export async function codingJob(args, headers, store) {
  let id;
  if (store) id=await store.read("coding-job");
  else try { id = (await readFile(jobFile, "utf8")).trim(); }
  catch (error) { if (error.code !== "ENOENT") throw error; }
  async function api(path, options = {}) {
    const r = await fetch("https://api.openai.com/v1/agents/sessions" + path, {
      ...options, headers: { ...headers, "OpenAI-Beta": "agents=v1", "Content-Type": "application/json" }, signal: AbortSignal.timeout(30000),
    });
    if (!r.ok) { await upstreamError("coding.request",r); throw new Error("Agents API returned " + r.status); }
    const body = await r.text();
    return body ? JSON.parse(body) : {};
  }
  if (args.action === "status") {
    if (!id) return { result: "No cloud coding job has been started." };
    const sessionPath = "/" + encodeURIComponent(id);
    const turns = await api(sessionPath + "/turns?order=desc&limit=1");
    const turn = turns.data?.[0];
    if (!turn) return { result: "Session created. Waiting for the first coding turn." };
    const items = await api(sessionPath + "/turns/" + encodeURIComponent(turn.id) + "/items?order=desc&limit=30");
    const messages = items.data.filter(i => i.role === "assistant" && i.type === "message");
    const message = messages.find(i => i.phase === "final_answer") ?? messages[0];
    const output = (message?.content ?? []).filter(c => c.type === "output_text").map(c => c.text).join(" ");
    return { result: turn.status + ". " + output.slice(0, 6000) };
  }
  if (args.action === "follow_up" || args.action === "cancel") {
    if (!id) return { result: "Start a coding job first." };
    if (args.action === "follow_up" && (!args.task?.trim() || args.task.length > 8000)) throw Error("A follow-up is required.");
    const event = args.action === "cancel" ? { type: "agent.session.input.cancel" } : {
      type: "agent.session.input.message", input: [{ role: "user", content: [{ type: "input_text", text: args.task }] }]
    };
    await api("/" + encodeURIComponent(id) + "/events", { method: "POST", body: JSON.stringify({ events: [event] }) });
    return { result: args.action === "cancel" ? "Cancellation requested." : "Follow-up submitted to the same workspace." };
  }
  if (args.action !== "start" || !args.task?.trim() || args.task.length > 8000) throw new Error("A coding task is required.");
  if (submitting) return { result: "A coding job is being submitted." };
  submitting = true;
  try {
    if (id && ["queued","in_progress","requires_action"].includes((await api("/" + encodeURIComponent(id))).status)) return { result: "Your current job is still running." };
    const r = await api("", { method: "POST", body: JSON.stringify({ agent: { model: "gpt-6-astra",
      instructions: "Work in the isolated sample project. Write files and run tests locally. Report files changed, test evidence and the diff in concise spoken language. This workspace has no personal repository access." },
      environment: { type: "openai_hosted" },
      input: args.task }) });
    if (store) await store.write("coding-job",r.id);
    else {
      await writeFile(new URL(".env.coding-job.tmp", import.meta.url), r.id, { mode: 0o600 });
      await rename(new URL(".env.coding-job.tmp", import.meta.url), jobFile);
    }
    return { result: "Cloud coding job submitted. Ask for coding status to hear its result." };
  } finally { submitting = false; }
}
