import { readFileSync, writeFileSync } from "node:fs";
import { randomBytes } from "node:crypto";
import { spawnSync } from "node:child_process";
import { join } from "node:path";

export const port = Number(process.env.DIGIEYE_BACKEND_PORT ?? 8787);
if (!Number.isInteger(port) || port < 1 || port > 65535) throw Error("Invalid DigiEye backend port.");
export const origin = "http://127.0.0.1:" + port;

export function deviceToken() {
  const file = new URL(".env.device", import.meta.url);
  try { writeFileSync(file, randomBytes(32).toString("hex"), { mode: 0o600, flag: "wx" }); }
  catch (error) { if (error.code !== "EEXIST") throw error; }
  const token = readFileSync(file, "utf8").trim();
  if (!/^[a-f0-9]{64}$/.test(token)) throw new Error("Invalid local pairing file.");
  return token;
}

if (process.argv[2] === "pair") {
  const adb = process.env.ANDROID_HOME ? join(process.env.ANDROID_HOME, "platform-tools/adb") : "adb";
  const device = process.argv[3] ? ["-s", process.argv[3]] : [];
  function run(args, input) {
    const result = spawnSync(adb, [...device, ...args], { input, encoding: "utf8" });
    if (result.status !== 0) throw new Error(result.stderr || "ADB pairing failed.");
  }
  run(["shell", "run-as", "com.digieye", "mkdir", "-p", "files"]);
  run(["shell", "run-as", "com.digieye", "sh", "-c", "'umask 077; cat > files/live-device'"], deviceToken());
  run(["reverse", "tcp:8787", "tcp:" + port]);
  console.log("Paired the DigiEye debug app to the local backend.");
}
