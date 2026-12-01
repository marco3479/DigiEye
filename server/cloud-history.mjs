import {cloudOrigin} from "./cloud-http.mjs";
import {recordError} from "./diagnostics.mjs";
import {get, put, BlobPreconditionFailedError} from "@vercel/blob";
import webpush from "web-push";
import {HistoryState} from "./conversation-history.mjs";

export const archivePath = "family/archive-v1.json";
export {cloudOrigin as companionOrigin};

export async function readArchive() {
  const file = await get(archivePath,{access:"private",useCache:false});
  if (!file || file.statusCode !== 200) throw Error("Archive unavailable");
  // Compressed GET responses carry W/ before the storage revision. Blob
  // conditional writes expect the original quoted revision, as returned by HEAD.
  return {state:await new Response(file.stream).json(),etag:file.blob.etag.replace(/^W\//,"")};
}

class CloudHistory extends HistoryState {
  save() { this.changed = true; }
}

// Re-run the entire authenticated operation on conflict, including pairing and
// revocation checks. A losing write must never trigger a notification.
export async function transact(operation, storage = readArchive, write = put, push = webpush.sendNotification) {
  for (let attempt=0; attempt<6; attempt++) {
    const {state,etag} = await storage();
    let subscription;
    const history = new CloudHistory(state,cloudOrigin,sub=>{subscription=sub;});
    history.ticket = state.ticket;
    const ticketBefore = JSON.stringify(history.ticket);
    const result = operation(history);
    if (!history.changed && JSON.stringify(history.ticket) === ticketBefore) return result;
    state.ticket = history.ticket;
    try {
      await write(archivePath,JSON.stringify(state),{access:"private",ifMatch:etag,contentType:"application/json"});
    } catch (error) {
      if (error instanceof BlobPreconditionFailedError && attempt < 5) continue;
      throw error;
    }
    if (subscription) {
      await push(subscription,null,{TTL:3600,timeout:5000,vapidDetails:{
        subject:cloudOrigin,...state.vapid
      }}).catch(error=>recordError("notification.deliver",error));
    }
    return result;
  }
}
