import {observed,recordError} from "../diagnostics.mjs";
import {cloudOrigin,json,readBody,pairedDevice} from "../cloud-http.mjs";
import {BlobError} from "@vercel/blob";
import {services} from "../cloud-state.mjs";
import {createProviders} from "../providers.mjs";
import {codingJob} from "../work.mjs";
import {cloudScript} from "../cloud-script.mjs";
import {memoUpload} from "../cloud-memo.mjs";
const accounts=createProviders(services,cloudOrigin);

export default {fetch:observed("services",async request => {
  const url=new URL(request.url),op=url.searchParams.get("op");
  if (request.method==="GET" && op==="oauth") {
    const service=url.searchParams.get("service");
    if (!["google","gmail","x"].includes(service)) return json(404,{});
    url.pathname="/oauth/"+service;
    try {await accounts.completeConnection(url);return json(200,{result:"Account connected. Return to DigiEye."});}
    catch (error) { recordError("oauth.callback",error); return json(400,{error:"Connection expired or declined. Start sign-in again."});}
  }
  if (!pairedDevice(request)) return json(401,{error:"Pair the phone first."});
  if (request.method!=="POST") return json(405,{});
  const headers={Authorization:"Bearer "+process.env.OPENAI_API_KEY};
  try {
    if (op==="memo-part" || op==="memo-finish") return await memoUpload(request,url,headers);
    const data=JSON.parse(await readBody(request,op==="script"?3500000:1000000));
    if (op==="connect") return json(200,await accounts.beginConnection(data.service));
    if (op==="provider" && ["timeline","mentions"].includes(data.action) && process.env.DIGIEYE_X_PAID_READS!=="1") {
      return json(200,{usePhone:true,result:"X API spending is disabled. Read X on the unlocked phone."});
    }
    if (op==="provider") return json(200,await accounts.providerAction(data.action,data));
    if (op==="script") return json(200,await cloudScript(data));
    if (op==="coding") {
      const run=()=>codingJob(data,headers,services);
      return json(200,data.action==="start" ? await services.lock("coding-submit",run) : await run());
    }
    return json(404,{});
  } catch(error) {
    recordError("service.action",error);
    if (error instanceof BlobError) {
      console.error("service.storage", {kind:error.constructor.name,op});
      return json(503,{code:"storage_unavailable",error:"DigiEye’s cloud storage is temporarily unavailable for this action. You can continue with another phone task."});
    }
    if(error instanceof RangeError) return json(413,{error:"Request is too large."});
    // Only return controlled, user-actionable receipts. Storage and upstream
    // exceptions can contain request URLs and internal details.
    const safe=/^(?:Connect |Configure the |Reconnect |Agents API returned \d+$|(?:gmail|google|x) returned \d+\.$|Account authorization failed|An operation is already in progress|Phone script stopped|The script changed during replay)/;
    return json(400,{error:safe.test(error.message)?error.message:"Could not complete this DigiEye operation."});
  }
})};
