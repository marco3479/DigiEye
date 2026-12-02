import test from "node:test";
import assert from "node:assert/strict";
import {summarizeLatency} from "./voice/latency.mjs";

test("the latency gate uses the recent device timings and distinguishes missing evidence from a pass", () => {
  const line = (ms, role="Phone") => ({role,text:"Voice timing · start to greeting playback · "+ms+" ms"});
  const sessions = Array.from({length:20}, (_,i)=>({started:i+1,lines:[line(9000,"You"),line(2000),line(15)]}));
  sessions.push({started:0,lines:[line(9000)]});
  const [startup,reply] = summarizeLatency(sessions);
  assert.deepEqual([startup.samples,startup.p50,startup.p95,startup.status],[20,2000,2000,"pass"]);
  assert.equal(reply.status,"collecting");
  // Two slow starts cross the nearest-rank 95th percentile in twenty samples.
  for (const s of sessions.slice(0,2)) s.lines[1]=line(3100);
  assert.equal(summarizeLatency(sessions)[0].status,"slow");
});
