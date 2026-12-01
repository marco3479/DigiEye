// Run once, with the private production Blob store in the environment.
// Refuse to replace an existing archive. Never copy local admin credentials.
import {readFileSync} from "node:fs";
import {get,put} from "@vercel/blob";
import webpush from "web-push";
import {isDeepStrictEqual} from "node:util";
import {archivePath,readArchive} from "./cloud-history.mjs";

const source = JSON.parse(readFileSync(new URL("./.env-companion/history.json",import.meta.url)));
const sessions = source.sessions.map(({sharedWith,...session})=>session);
const state = {sessions,assistantName:source.assistantName,vapid:webpush.generateVAPIDKeys()};
if (await get(archivePath,{access:"private",useCache:false})) throw Error("Existing cloud archive; import stopped.");
await put(archivePath,JSON.stringify(state),{access:"private",allowOverwrite:false,contentType:"application/json"});
const copy = await readArchive();
if (!isDeepStrictEqual(copy.state.sessions,sessions)) throw Error("Archive verification failed.");
console.log("Verified "+sessions.length+" imported conversations, including every line.");
