import {checkedWakeProfile} from "./wake-profile.mjs";
import {createHash, randomBytes, randomInt} from "node:crypto";
import {existsSync, mkdirSync, readFileSync, renameSync, writeFileSync} from "node:fs";
import {join} from "node:path";

// Keep instrumentation in the admin timeline. Conversation recall needs the
// user's instructions, spoken answers, approvals, errors, and verified receipts.
export function isDiagnostic(line) {
  return line.role === "Phone" && /^(?:History lookup ·|Error detail ·|Working cue$|Action [0-9]+ (?:started|returned) ·|Script step [0-9]+ (?:started|returned) ·|Script: [0-9]+ phone actions|Voice transport ·)/.test(line.text);
}
export const digest = value => createHash("sha256").update(value).digest("hex");
export class HistoryState {
  constructor(state, origin, onComplete = () => {}) {
    this.state = state;
    this.origin = origin;
    this.onComplete = onComplete;
  }
  sessions(shared = false) {
    return this.state.sessions.filter(s => !shared || (this.state.browser && s.sharedWith === this.state.browser))
      .map(({sharedWith,version,review,...rest}) => shared && review ? {...rest,review} :
        review ? {...rest,reviewStatus:review.status} : rest);
  }
  recall({mode,query,id,cursor=0,offset=0,before,exclude}) {
    if (!Number.isSafeInteger(before) || !Number.isSafeInteger(cursor) || cursor<0 || !Number.isSafeInteger(offset) || offset<0) throw Error("Invalid history request.");
    const sessions=this.state.sessions.filter(s=>s.id!==exclude && s.started<before && s.lines.some(l=>l.role==="You" && l.text.trim()));
    const useful = s => s.lines.filter(l=>l.text.trim() && !isDiagnostic(l));
    const brief = l => ({role:l.role,text:l.text.slice(0,550)});
    if (mode==="latest") {
      const s=sessions[0];
      if (!s) return {found:false};
      const lines=useful(s);
      const instructions = session => useful(session).filter(l=>l.role==="You").slice(-4)
        .map(l=>({role:l.role,text:l.text.length>1800 ? l.text.slice(0,1100)+" … "+l.text.slice(-690) : l.text}));
      const receipts = session => useful(session).filter(l=>l.role==="Phone" &&
        /^(?:Verified|Saved|Finished|Moved|Created|Assigned)\b/i.test(l.text)).slice(-3).map(brief);
      return {id:s.id,started:s.started,ended:s.ended,firstRequest:brief(lines.find(l=>l.role==="You")),
        verifiedReceipts:receipts(s),lastRequests:instructions(s),recent:lines.slice(-15).map(brief),lineCount:lines.length,
        preceding:sessions.slice(1,3).map(prior=>({id:prior.id,started:prior.started,
          lastRequests:instructions(prior),verifiedReceipts:receipts(prior)}))};
    }
    if (mode==="search") {
      if (typeof query!=="string" || !query.trim() || query.length>180) throw Error("Use short search terms.");
      const fold=t=>t.normalize("NFD").replace(/\p{M}/gu,"").toLowerCase();
      const terms=fold(query).trim().split(/\s+/);
      const hits=[];
      for (const s of sessions) {
        const matches=useful(s).map((line,index)=>{
          const text=fold(line.text);
          const score=terms.filter(term=>text.includes(term)).length;
          return {line,index,score,at:Math.max(0,text.indexOf(terms.find(term=>text.includes(term)) ?? ""))};
        }).filter(l=>l.score).sort((a,b)=>b.score-a.score || b.index-a.index);
        if (matches.length) hits.push({id:s.id,started:s.started,score:matches[0].score,excerpts:matches.slice(0,3).map(({line,index,at})=>
          ({role:line.role,cursor:index,text:line.text.slice(Math.max(0,at-160),at+320)}))});
      }
      hits.sort((a,b)=>b.score-a.score || b.started-a.started);
      return {matches:hits.slice(cursor,cursor+5),next:hits.length>cursor+5?cursor+5:null};
    }
    if (mode!=="read") throw Error("Choose latest, search, or read.");
    const s=sessions.find(s=>s.id===id);
    if (!s) return {found:false};
    const all=useful(s);
    if (offset && (!all[cursor] || offset>=all[cursor].text.length)) throw Error("Invalid line offset.");
    const lines=[];
    let remaining=4500;
    while (cursor<all.length && lines.length<8 && remaining>0) {
      const line=all[cursor];
      const text=line.text.slice(offset,offset+remaining);
      lines.push({role:line.role,text});
      remaining-=text.length;
      offset+=text.length;
      if (offset===line.text.length) {cursor++;offset=0;}
    }
    return {id:s.id,started:s.started,lines,next:cursor<all.length?cursor:null,nextOffset:offset};
  }
  calibrationStatus() {
    const w=this.state.wakeProfile;
    return {revision:w?.revision ?? 0, applied:w?.applied ?? 0, configured:!!w?.profile};
  }
  setWakeProfile(value,revision) {
    const current=this.calibrationStatus();
    if(revision!==current.revision) throw Error("Calibration changed. Reopen the recorder.");
    this.state.wakeProfile={revision:current.revision+1,applied:current.applied,profile:checkedWakeProfile(value)};
    this.save();
    return this.calibrationStatus();
  }
  assistantName() {
    return this.state.assistantName ?? {name:"Digi",active:"Digi",revision:0};
  }
  setAssistantName(value) {
    const name=typeof value==="string" ? value.trim().normalize("NFC") : "";
    if (!/^\p{L}{2,24}$/u.test(name)) throw Error("Choose one name with 2 to 24 letters.");
    const previous=this.assistantName();
    if (previous.name===name && !previous.error) return previous;
    this.state.assistantName={name,active:previous.active,revision:previous.revision+1};
    this.save();
    return this.assistantName();
  }
  phone(input) {
    switch (input.action) {
      case "assistant_name": {
        const setting=input.name===undefined ? this.assistantName() : this.setAssistantName(input.name);
        const w=this.state.wakeProfile;
        if (!w || !Number.isSafeInteger(input.wakeRevision)) return setting;
        if (input.wakeRevision===w.revision) {
          if (w.applied!==w.revision) { w.applied=w.revision;this.save(); }
          return setting;
        }
        return {...setting,wakeProfile:{revision:w.revision,profile:w.profile}};
      }
      case "assistant_name_applied": {
        const state=this.assistantName();
        if (input.revision!==state.revision) return state;
        if (input.unsupported) {
          this.state.assistantName={...state,name:state.active,error:"The phone cannot recognize that name offline. Choose a different name."};
        } else {
          if (input.active!==state.name) return state;
          this.state.assistantName={...state,active:state.name};
        }
        this.save();
        return this.assistantName();
      }
      case "recall": return this.recall(input);
      case "list": return {sessions:this.sessions(), paired:!!this.state.browser, origin:this.origin};
      case "mac_pair": {
        if (!this.state.browser) throw Error("Pair the first admin browser from the phone running DigiEye.");
        const code=String(randomInt(10000000,100000000));
        this.macTicket={hash:digest(code),viewer:this.state.browser,until:Date.now()+300000,attempts:0};
        return {code};
      }
      case "pair": {
        if (!this.origin) throw Error("Start the home-network companion on the Mac first.");
        const code = String(randomInt(10000000,100000000));
        this.ticket = {hash:digest(code),until:Date.now()+300000,attempts:0,includeArchive:input.includeArchive === true};
        return {code,origin:this.origin};
      }
      case "revoke":
        delete this.ticket;
        delete this.macTicket; delete this.state.macViewer;
        delete this.state.browser;
        delete this.state.subscription;
        delete this.state.pairedAt;
        this.save();
        return {ok:true};
      case "update": return this.update(input.session);
      default: throw Error("Unknown history operation.");
    }
  }
  update(s) {
    if (!s || !/^[0-9a-f-]{16,48}$/.test(s.id) || !Number.isSafeInteger(s.started) ||
        !Number.isSafeInteger(s.version) || typeof s.ended !== "boolean" || !Array.isArray(s.lines) ||
        s.lines.length > 600 || !s.lines.every(l => l && ["You","DigiEye","Phone"].includes(l.role) &&
          typeof l.text === "string" && l.text.length <= 48000)) throw Error("Invalid conversation.");
    const prior = this.state.sessions.find(item => item.id === s.id);
    if (prior && (prior.ended || prior.version >= s.version)) return {ok:true,through:prior.lines.length};
    const offset=s.offset ?? 0;
    if (!Number.isSafeInteger(offset) || offset<0 || offset>(prior?.lines.length ?? 0)) throw Error("Conversation archive offset missing.");
    const lines=offset ? [...prior.lines.slice(0,offset),...s.lines] : s.lines;
    const sharedWith = prior ? prior.sharedWith : (s.started >= this.state.pairedAt ? this.state.browser : undefined);
    const entry = {id:s.id, started:prior?.started ?? s.started, ended:s.ended, version:s.version, lines, sharedWith};
    this.state.sessions = [entry,...this.state.sessions.filter(item => item.id !== s.id)]
      .sort((a,b) => b.started-a.started).slice(0,30);
    this.save();
    if (entry.ended && sharedWith && sharedWith === this.state.browser && entry.lines.length) this.onComplete(this.state.subscription);
    return {ok:true,through:lines.length};
  }
  redeem(code) {
    const ticket = this.ticket;
    if (!ticket || Date.now() >= ticket.until || ticket.attempts >= 5) return;
    ticket.attempts++;
    if (!/^\d{8}$/.test(code) || ticket.hash !== digest(code)) return;
    delete this.ticket;
    const secret = randomBytes(32).toString("hex");
    delete this.state.macViewer; delete this.macTicket;
    this.state.browser = digest(secret);
    this.state.pairedAt = Date.now();
    if (ticket.includeArchive) for (const session of this.state.sessions) session.sharedWith = this.state.browser;
    delete this.state.subscription;
    this.save();
    return secret;
  }
  redeemMac(code) {
    const t=this.macTicket;
    if (!t || t.viewer!==this.state.browser || t.until<Date.now() || t.attempts>=5) return;
    t.attempts++;
    if (t.hash!==digest(code)) return;
    delete this.macTicket;
    return this.macCredential();
  }
  macCredential() {
    const secret=randomBytes(32).toString("hex");
    this.state.macViewer=digest(secret); this.save();
    return secret;
  }
  authorizedMac(secret) {return !!this.state.browser && !!secret && this.state.macViewer===digest(secret);}
  authorized(secret) { return !!secret && this.state.browser === digest(secret); }
  subscribe(sub) {
    const url = new URL(sub.endpoint);
    if (url.protocol !== "https:" || url.port || url.username || url.password ||
        !["web.push.apple.com","fcm.googleapis.com","updates.push.services.mozilla.com"].some(host => url.hostname === host || url.hostname.endsWith("."+host)) ||
        !/^[\w-]{80,100}$/.test(sub.keys?.p256dh) || !/^[\w-]{20,28}$/.test(sub.keys?.auth)) throw Error("Unsupported push subscription.");
    this.state.subscription = {endpoint:url.href,keys:{p256dh:sub.keys.p256dh,auth:sub.keys.auth}};
    this.save();
  }
}

export class ConversationHistory extends HistoryState {
  constructor(directory, origin = "", onComplete = () => {}) {
    mkdirSync(directory,{recursive:true,mode:0o700});
    const file = join(directory,"history.json");
    super(existsSync(file) ? JSON.parse(readFileSync(file,"utf8")) : {sessions:[]}, origin, onComplete);
    this.file = file;
  }
  save() {
    writeFileSync(this.file+".tmp",JSON.stringify(this.state),{mode:0o600});
    renameSync(this.file+".tmp",this.file);
  }
}
