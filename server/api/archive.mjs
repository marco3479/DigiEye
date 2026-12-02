import {observed,recordError} from "../diagnostics.mjs";
import {reviewEnded} from "../session-review.mjs";
import {pairedDevice, readBody, json} from "../cloud-http.mjs";
import {companionOrigin, transact} from "../cloud-history.mjs";

const browserPaths = new Set(["history","pair","unpair","notifications","assistant-name","review-choice","retry-review","wake-profile","calibration-status"]);
const phoneActions = new Set(["list","recall","update","pair","revoke","assistant_name","assistant_name_applied"]);
export async function handleArchive(request, transaction = transact, generateReview) {
  const op = new URL(request.url).searchParams.get("op");
  // The direct phone endpoint explicitly uses the device bearer, even though
  // the companion also exposes a browser route named /history.
  const phone = op === "phone";
  const cookie = /(?:^|; *)digieye=([0-9a-f]{64})(?:;|$)/.exec(request.headers.get("cookie") ?? "")?.[1];
  if (phone) {
    if (!pairedDevice(request)) return json(401,{error:"Pair this phone first."});
    if (request.method !== "POST") return json(405,{});
  } else {
    if (!browserPaths.has(op)) return json(404,{});
    if (request.method !== (op === "history" ? "GET" : "POST")) return json(405,{});
    if (op !== "history" && request.headers.get("origin") !== companionOrigin) return json(403,{error:"Open the paired companion."});
    if (op !== "pair" && !cookie) return json(403,{error:"Pair this browser first."});
  }
  let input;
  try {
    input = request.method === "POST" ? JSON.parse(await readBody(request,phone ? 512000 : op==="wake-profile" ? 24000 : 8192)) : {};
    if (!input || typeof input !== "object") return json(400,{});
  } catch (error) {recordError("archive.decode",error);return json(error instanceof RangeError ? 413 : 400,{});}
  if (phone && !phoneActions.has(input.action)) return json(400,{error:"Invalid history operation."});
  if (!phone && op === "pair" && !/^\d{8}$/.test(input.code)) return json(403,{error:"Enter the eight-digit code from the Motorola."});
  try {
    const result = await transaction(history=>{
      try {
        if (phone) return json(200,history.phone(input));
        if (op === "pair") {
          const credential = history.redeem(String(input.code));
          if (!credential) return json(403,{error:"Invalid or expired code. Request another on the Motorola."});
          const reply = json(200,{ok:true});
          reply.headers.set("Set-Cookie","digieye="+credential+"; HttpOnly; Secure; SameSite=Strict; Path=/; Max-Age=2592000");
          return reply;
        }
        if (!history.authorized(cookie)) return json(403,{error:"Pair this browser first."});
        if (op === "history") return json(200,{sessions:history.sessions(true),reviews:true,assistant:history.assistantName(),calibration:history.calibrationStatus(),key:history.state.vapid.publicKey});
        if (op === "review-choice" || op === "retry-review") {
          const s=history.state.sessions.find(s=>s.id===input.id && s.ended && s.sharedWith===history.state.browser);
          if(!s) return json(404,{error:"Conversation unavailable."});
          if(op==="retry-review") return json(200,{ok:true});
          if(!Number.isInteger(input.index) || !s.review?.suggestions?.[input.index] || !["approved","dismissed","pending"].includes(input.choice)) return json(400,{error:"Unknown suggestion."});
          s.review.suggestions[input.index].decision=input.choice;history.save();return json(200,{ok:true});
        }
        if (op === "calibration-status") return json(200,history.calibrationStatus());
        if (op === "wake-profile") return json(200,history.setWakeProfile(input.profile,input.revision));
        if (op === "assistant-name") return json(200,history.setAssistantName(input.name));
        if (op === "notifications") history.subscribe(input);
        if (op === "unpair") {
          history.phone({action:"revoke"});
          const reply = json(200,{ok:true});
          reply.headers.set("Set-Cookie","digieye=; HttpOnly; Secure; SameSite=Strict; Path=/; Max-Age=0");
          return reply;
        }
        return json(200,{ok:true});
      } catch (error) {recordError("archive.action",error);return json(400,{error:"Could not apply this history request."});}
    });
    if (result.ok && ((phone && input.action==="update" && input.session?.ended) || op==="retry-review")) {
      // Persist before scoring. Duplicate final packets and explicit retries share a lease.
      await reviewEnded(phone ? input.session.id : input.id,transaction,generateReview).catch(error=>recordError("archive.review",error));
    }
    return result;
  } catch (error) {recordError("archive.storage",error);return json(503,{code:"history_unavailable",error:"Conversation history is temporarily unavailable on DigiEye’s server. You can continue talking to Moto."});}
}
export default {fetch:observed("archive",request=>handleArchive(request))};
