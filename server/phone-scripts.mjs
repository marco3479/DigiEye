import {randomUUID} from "node:crypto";
import {getQuickJS} from "quickjs-emscripten";

const running = new Map();
function release(id) {
  const script=running.get(id);
  if (!script) return;
  clearTimeout(script.timeout);
  running.delete(id);
  script.vm.dispose();
  script.runtime.dispose();
}
function evaluate(script,code) {
  script.deadline = Date.now()+100;
  const result = script.vm.evalCode(code);
  if (result.error) { result.error.dispose(); throw Error("Phone script stopped on a JavaScript error or execution limit."); }
  try { return script.vm.getString(result.value); }
  finally {result.value.dispose();}
}
export async function scriptStep(input) {
  if(input.action==="close") {release(input.id); return {done:true};}
  let id=input.id, script=running.get(id);
  if(input.action==="start") {
    if(typeof input.code!=="string" || input.code.length>12000) throw Error("Provide a short JavaScript generator body.");
    const engine=await getQuickJS();
    if(running.size>=4) throw Error("Too many scripts running.");
    id=randomUUID();
    const runtime=engine.newRuntime();
    runtime.setMemoryLimit(8*1024*1024);
    runtime.setMaxStackSize(256*1024);
    const vm=runtime.newContext();
    script={vm,runtime,deadline:0,steps:0,timeout:setTimeout(()=>release(id),5*60000)};
    runtime.setInterruptHandler(()=>Date.now()>script.deadline);
    running.set(id,script);
    try {
      evaluate(script,'const phone=(name,args={})=>({name,args}); const task=(function*(){ "use strict";\n'+input.code+'\n})(); ""');
    } catch(error){release(id);throw error;}
  } else if(input.action!=="next" || !script || input.step!==script.steps) throw Error("Script step expired or already consumed.");
  try {
    if (++script.steps>33) throw Error("Script reached the maximum of 32 phone actions.");
    const receipt=JSON.stringify(input.receipt ?? null);
    if(receipt.length>100000) throw Error("Phone result is too large for the script.");
    const failed=typeof input.failure==="string";
    const resume=failed ? "task.throw(new Error("+JSON.stringify(input.failure.slice(0,600))+"))" : "task.next("+receipt+")";
    let raw;
    try {raw=evaluate(script,"JSON.stringify("+resume+")");}
    catch (error) {
      if (failed) throw Error("Phone step failed: "+input.failure.slice(0,600));
      throw error;
    }
    if(raw.length>64000) throw Error("Script result is too large.");
    const result=JSON.parse(raw);
    if(result.done) {release(id);return {done:true,result:result.value ?? "Finished."};}
    if(!result.value || typeof result.value.name!=="string" || !result.value.args || Array.isArray(result.value.args) || typeof result.value.args!=="object")
      throw Error("Yield phone(toolName, arguments) to perform a step.");
    return {done:false,id,step:script.steps,call:result.value};
  } catch(error){release(id);throw error;}
}
