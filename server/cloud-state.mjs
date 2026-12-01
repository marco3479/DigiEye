// This document is separate from the browser-readable conversation archive.
import {get,put,BlobPreconditionFailedError} from "@vercel/blob";
import {randomUUID} from "node:crypto";
const path="family/services-v1.json";

export async function stateChange(change) {
  for (let i=0;i<8;i++) {
    const file=await get(path,{access:"private",useCache:false});
    if (!file?.stream) throw Error("DigiEye services have not been initialized.");
    const state=await new Response(file.stream).json();
    const before=JSON.stringify(state);
    const result=change(state);
    const after=JSON.stringify(state);
    if (after===before) return result;
    try {
      await put(path,after,{access:"private",ifMatch:file.blob.etag.replace(/^W\//,""),contentType:"application/json"});
      return result;
    } catch(error) {
      if (!(error instanceof BlobPreconditionFailedError) || i===7) throw error;
    }
  }
}
export async function initializeServices(initial) {
  if (await get(path,{access:"private",useCache:false})) return;
  await put(path,JSON.stringify(initial),{access:"private",allowOverwrite:false,contentType:"application/json"});
}
export async function withServiceLock(key,operation) {
  const id=randomUUID();
  const acquired=await stateChange(state=>{
    if (state[key]?.until>Date.now()) return false;
    state[key]={id,until:Date.now()+180000};return true;
  });
  if (!acquired) throw Error("An operation is already in progress. Try again shortly.");
  try {return await operation();}
  finally {await stateChange(state=>{if(state[key]?.id===id) delete state[key];});}
}
export const services={
  read:key=>stateChange(s=>s[key]),
  write:(key,value)=>stateChange(s=>{s[key]=value;}),
  consume:(key,id)=>stateChange(s=>{
    if (s[key]?.state!==id) return null;
    const entry=s[key];delete s[key];return entry;
  }),
  lock:withServiceLock
};
