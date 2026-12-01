import { deviceToken, origin } from "./device.mjs";
const service = process.argv[2];
if (!["google","gmail","x"].includes(service)) throw Error("Choose google, gmail or x.");
const r = await fetch(origin + "/connect", { method:"POST", headers: { Authorization:"Bearer " + deviceToken() }, body: JSON.stringify({ service }) });
const result = await r.json();
if (!r.ok) throw Error(result.error);
console.log("Open this address on this computer to connect your account:\n" + result.url);
