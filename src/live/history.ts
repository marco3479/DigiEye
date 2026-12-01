import {errorDetails} from "../../server/error-details.cjs";
import Phone from "../../modules/accessibility-capture";

export type Line = {role:"You" | "DigiEye" | "Phone"; text:string; at?:number};
export type Conversation = {id:string; started:number; lines:Line[]; ended:boolean};
export async function historyRequest(action:string, extra:Record<string,unknown> = {}) {
  return JSON.parse(await Phone.liveRequest("history", JSON.stringify({action,...extra})));
}

// Coalesce token-sized fragments, preserving the service's spaces and speaker changes.
// One request may be in flight per conversation. A final snapshot supersedes partial ones.
export function saveLocalError(session:string, detail:string) {
  void Phone.saveErrorDetail(session,detail).catch(() => console.warn("DigiEye could not write its local diagnostics."));
}

export class ConversationLog {
  readonly started = Date.now();
  readonly id = this.started.toString(16)+"-"+Math.random().toString(16).slice(2).padEnd(12,"0");
  private lines:Line[] = [];
  private version = 0;
  private packet = 0;
  private offset = 0;
  private ended = false;
  private writing = false;
  private scheduled?:Promise<void>;
  private attempts = 0;
  constructor(private notifyFailure:()=>void) { Phone.trackDiagnosticSession(this.id,true); }
  add(role:Line["role"], text:string, separate = false) {
    if (role === "Phone" && text.startsWith("Error detail · ")) saveLocalError(this.id,text);
    if (!text || this.ended) return;
    const last = this.lines[this.lines.length-1];
    if (last?.role === role && !separate && last.text.length + text.length < 24000) last.text += text;
    else this.lines.push({role,text,at:Date.now()});
    this.version++;
    this.schedule();
  }
  private schedule(delay = 1000) {
    if (this.scheduled || this.writing) return;
    const timer = Phone.waitForVoiceTimer(delay);
    this.scheduled = timer;
    void timer.then(() => {
      if (this.scheduled === timer) void this.flush();
    });
  }
  finish() {
    if (this.ended) return;
    this.ended = true;
    Phone.trackDiagnosticSession(this.id,false);
    this.version++;
    this.scheduled = undefined;
    if (this.lines.length) void this.flush();
  }
  private async flush() {
    this.scheduled = undefined;
    if (this.writing) return;
    this.writing = true;
    const version = this.version;
    let failed = false;
    // The last line can still receive transcript fragments. Retire only lines
    // acknowledged by the archive, keeping each request below its transport limit.
    const lines:Line[] = [];
    let chars=0;
    for (const line of this.lines) {
      if (lines.length && (chars+line.text.length>48000 || lines.length>=100)) break;
      lines.push({...line}); chars+=line.text.length;
    }
    const partial=lines.length<this.lines.length;
    try {
      const reply=await historyRequest("update",{session:{id:this.id,started:this.started,version:++this.packet,
        offset:this.offset,ended:this.ended && !partial,lines}});
      if (reply.through===this.offset+lines.length) {
        const retire=partial ? lines.length : Math.max(0,lines.length-1);
        this.lines.splice(0,retire);
        this.offset+=retire;
      } else if (this.offset || partial) throw Error("Conversation archive needs updating.");
      this.attempts = 0;
    } catch (error) {
      failed = true; this.attempts++;
      // The failed destination cannot be used to report its own failure.
      saveLocalError(this.id,"History sync · " + JSON.stringify({attempt:this.attempts,offset:this.offset,error:errorDetails(error)}));
    }
    finally {this.writing = false;}
    if (failed && this.attempts >= 5) { this.notifyFailure(); return; }
    if (failed || partial || version !== this.version) this.schedule(failed ? this.attempts * 1500 : this.ended ? 0 : 800);
  }
}
