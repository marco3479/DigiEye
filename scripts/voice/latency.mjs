import {readFile} from "node:fs/promises";
import {pathToFileURL} from "node:url";

const budgets = [
  ["start to greeting playback", 3000],
  ["caller transcript to reply transcript", 2500],
];

export function summarizeLatency(sessions) {
  const recent = [...sessions].sort((a,b) => b.started-a.started).slice(0,20);
  return budgets.map(([name,target]) => {
    const samples = [];
    const prefix = "Voice timing · " + name + " · ";
    for (const session of recent) {
      for (const line of session.lines) {
        if (line.role !== "Phone" || !line.text.startsWith(prefix)) continue;
        const match = /^(\d+) ms$/.exec(line.text.slice(prefix.length));
        if (match) {
          samples.push(Number(match[1]));
          break;
        }
      }
    }
    samples.sort((a,b) => a-b);
    const percentile = p => samples[Math.ceil(samples.length*p)-1];
    const p95 = percentile(.95);
    return {name, target, samples:samples.length, p50:percentile(.50), p95,
      status:samples.length < 10 ? "collecting" : p95 > target ? "slow" : "pass"};
  });
}

if (process.argv[1] && pathToFileURL(process.argv[1]).href === import.meta.url) {
  const [, , path, ...flags] = process.argv;
  if (!path || flags.some(flag => !["--check","--json"].includes(flag))) throw Error("Usage: node scripts/voice/latency.mjs HISTORY.json [--check] [--json]");
  const {sessions} = JSON.parse(await readFile(path,"utf8"));
  const results = summarizeLatency(sessions);
  if (flags.includes("--json")) console.log(JSON.stringify(results));
  else console.table(results);
  if (flags.includes("--check")) {
    if (results.some(row => row.status === "slow")) process.exitCode = 1;
    else if (results.some(row => row.status === "collecting")) process.exitCode = 2;
  }
}
