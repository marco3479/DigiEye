import Phone from "../../modules/accessibility-capture";

const permitted = new Set(["device_api","web_lookup","weather","battery","apps","read_app","recent_calls","memory","gmail","x_feed","settings","screen","audio_route","phone_access","home_files","note","contact","agenda","inbox","whatsapp_notifications","communicate","open_x","x_mentions","export_note"]);
export async function runPhoneScript(code:string, current:()=>boolean, act:(name:string,args:Record<string,any>)=>Promise<string>, timing?:(summary:string)=>void) {
  const started = Date.now();
  let bridgeMs = 0, toolMs = 0, steps = 0;
  const request = async (body:Record<string,unknown>) => {
    const before = Date.now();
    try { return JSON.parse(await Phone.localScript(JSON.stringify(body))); }
    finally {bridgeMs += Date.now()-before;}
  };
  let id:string|undefined;
  try {
    if (!current()) return "Session ended.";
    let next = await request({action:"start",code});
    while (!next.done) {
      id = next.id;
      if (!current()) return "Session ended.";
      const {name,args}=next.call;
      if (!permitted.has(name)) throw Error("This phone tool is unavailable inside a script.");
      const before = Date.now();
      steps++;
      timing?.("Script step "+steps+" started · "+name);
      let outcome = "returned";
      let receipt:unknown;
      let failure:string|undefined;
      try {
        const result=await act(name,args);
        if (/^(?:cancelled|session ended)\b|\b(?:cancelled|permission was declined)\.$/i.test(result)) { outcome="cancelled"; return result; }
        try {receipt=JSON.parse(result);} catch {receipt=result;}
      } catch (error) {
        outcome="failed";
        failure=error instanceof Error ? error.message : "The phone action failed.";
        if (/permission was declined|session ended|cancelled/i.test(failure)) return failure;
      } finally {
        const elapsed = Date.now()-before;
        toolMs += elapsed;
        timing?.("Script step "+steps+" "+outcome+" · "+name+" · "+elapsed+" ms");
      }
      if (!current()) return "Session ended.";
      next = await request({action:"next",id,step:next.step,receipt,failure});
    }
    id=undefined;
    return typeof next.result==="string" ? next.result : JSON.stringify(next.result);
  } finally {
    if(id) await request({action:"close",id}).catch(()=>{});
    timing?.("Script: "+steps+" phone actions, "+toolMs+" ms in phone tools, "+bridgeMs+" ms in on-device interpreter, "+(Date.now()-started)+" ms total.");
  }
}
