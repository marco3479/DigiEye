import {AsyncLocalStorage} from "node:async_hooks";
import {randomUUID} from "node:crypto";
import details from "./error-details.cjs";
const scope = new AsyncLocalStorage();
export function recordError(stage, error, fields = {}) {
  console.error(JSON.stringify({at:new Date().toISOString(), ...scope.getStore(), stage, ...fields, error:details.errorDetails(error)}));
}
export function observed(route, handler) {
  return request => {
    const supplied=request.headers.get("x-digieye-request-id");
    const requestId=/^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/i.test(supplied ?? "") ? supplied : randomUUID();
    const operation=new URL(request.url).searchParams.get("op") ?? "";
    const session=request.headers.get("x-digieye-session-id") ?? "";
    const sessionId=/^[a-f0-9]{8,16}-[a-f0-9]{8,16}$/.test(session) ? session : undefined;
    return scope.run({route,sessionId,op:/^[a-z-]{1,32}$/.test(operation) ? operation : "other",requestId},async()=>{
      let response;
      try { response=await handler(request); }
      catch(error) { recordError("unhandled",error); throw error; }
      if (!response.ok) recordError("http.response",{status:response.status});
      response.headers.set("X-DigiEye-Request-ID",requestId);
      return response;
    });
  };
}

// Called only on failed responses. Success bodies can contain mail, audio or SDP.
export async function upstreamError(stage,response) {
  let detail;
  if (response.body?.getReader) {
    const reader=response.body.getReader(), chunks=[];
    let size=0, truncated=false;
    try {
      while (size < 32768) {
        const {done,value}=await reader.read();
        if (done) break;
        const part=value.subarray(0,32768-size);
        chunks.push(part);size+=part.length;
      }
      if (size===32768) { truncated=true; await reader.cancel(); }
      const text=Buffer.concat(chunks).toString("utf8");
      try { detail=JSON.parse(text); }
      catch {
        const type=response.headers?.get?.("content-type") ?? "";
        detail={message:type.startsWith("text/plain") && text.trim() ? text : "No structured upstream error body.",
          type:truncated ? "truncated_body" : "non_json_response"};
      }
    } catch (error) { detail={message:"Could not read upstream error body.",cause:error}; }
    finally { reader.releaseLock(); }
  } else {
    try { detail=await response.json(); }
    catch { detail={message:"Upstream returned no readable JSON error."}; }
  }
  const reason=detail?.error ?? detail;
  recordError(stage,reason,{httpStatus:response.status,
    upstreamRequestId:details.clean(response.headers?.get?.("x-request-id") ?? ""),
    ...(typeof detail?.error_description === "string" ? {description:details.clean(detail.error_description)} : {})});
  return reason;
}
