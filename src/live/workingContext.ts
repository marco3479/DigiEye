// Volatile context for one conversation. Only the separate memory tool persists a personal fact.
type Source = "You" | "DigiEye" | "Phone";
type Entry = {source:Source; text:string; at:number};
export class WorkingContext {
  private first = "";
  private requests: string[] = [];
  private older: Entry[] = [];
  private recent: Entry[] = [];
  sizeSinceCheckpoint = 0;
  add(source:Source, fragment:string, separate=false, now=Date.now()) {
    if (!fragment) return;
    this.sizeSinceCheckpoint += fragment.length;
    const last=this.recent.at(-1);
    if (!separate && last?.source === source && now-last.at<3500) {
      last.text=(last.text+fragment).slice(-1400);
      last.at=now;
    } else this.recent.push({source,text:fragment.slice(0,1400),at:now});
    if (this.recent.length>12) {
      const entry=this.recent.shift()!;
      if (entry.source==="You") {
        if (!this.first) this.first=entry.text.slice(0,400);
        this.requests=[...this.requests,entry.text.slice(0,400)].slice(-3);
      }
      if (entry.source!=="DigiEye") this.older=[...this.older,{...entry,text:entry.text.slice(0,320)}].slice(-6);
    }
  }
  checkpoint() {
    this.sizeSinceCheckpoint=0;
    return JSON.stringify({firstUserRequest:this.first,recentCallerInstructions:this.requests,earlier:this.older,recent:this.recent},
      (key,value)=>key==="at"?undefined:value);
  }
}
