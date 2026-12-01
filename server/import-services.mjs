import {readFile} from "node:fs/promises";
import {initializeServices,services} from "./cloud-state.mjs";
await initializeServices({});
for (const [key,file] of [["coding-job",".env.coding-job"],["oauth-gmail",".env.oauth-gmail"]]) {
  const raw=await readFile(new URL(file,import.meta.url),"utf8").catch(e=>{if(e.code!=="ENOENT") throw e;});
  if (!raw) continue;
  const value=key==="coding-job"?raw.trim():JSON.parse(raw);
  await services.lock("import-"+key,async()=>{if (!await services.read(key)) await services.write(key,value);});
  if (!await services.read(key)) throw Error("Import could not be verified.");
  console.log("Private service state available: "+key);
}
