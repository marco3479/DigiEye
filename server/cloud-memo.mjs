import {recordError} from "./diagnostics.mjs";
import {put,get,del} from "@vercel/blob";
import {voiceRequest} from "./voice-request.mjs";
import {readBody,json} from "./cloud-http.mjs";
const chunkSize=3000000;
const limit=24*1024*1024;

export async function memoUpload(request,url,headers) {
  const id=url.searchParams.get("id"),size=Number(url.searchParams.get("size"));
  if (!/^[0-9a-f-]{36}$/.test(id??"") || !Number.isSafeInteger(size) || size<=4000000 || size>limit) return json(400,{error:"Invalid recording size or ID."});
  const count=Math.ceil(size/chunkSize);
  const part=i=>"temporary/memos/"+id+"/"+i;
  if (url.searchParams.get("op")==="memo-part") {
    const raw=url.searchParams.get("part"),n=Number(raw);
    if (raw===null || !Number.isInteger(n) || n<0 || n>=count) return json(400,{error:"Invalid recording part."});
    const expected=Math.min(chunkSize,size-n*chunkSize);
    const bytes=await readBody(request,expected);
    if (bytes.length!==expected) return json(400,{error:"Incomplete recording part."});
    await put(part(n),bytes,{access:"private",allowOverwrite:false,ttlDays:1,contentType:"application/octet-stream"});
    return json(200,{ok:true});
  }
  const paths=Array.from({length:count},(_,i)=>part(i));
  const chunks=await Promise.all(paths.map(async(path,i)=>{
    const file=await get(path,{access:"private",useCache:false});
    if (!file?.stream) throw Error("Missing recording part.");
    const bytes=Buffer.from(await new Response(file.stream).arrayBuffer());
    if (bytes.length!==Math.min(chunkSize,size-i*chunkSize)) throw Error("Incomplete recording part.");
    return bytes;
  }));
  try {return await voiceRequest({path:"/transcribe",read:async()=>Buffer.concat(chunks),headers},json);}
  finally {await del(paths).catch(error=>recordError("memo.cleanup",error));}
}
