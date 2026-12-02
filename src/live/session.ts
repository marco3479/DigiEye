import {errorDetails} from "../../server/error-details.cjs";
import { mediaDevices, MediaStream, RTCPeerConnection } from "react-native-webrtc";
import Phone from "../../modules/accessibility-capture";

import { WorkingContext } from "./workingContext";
import { HistoryLookup, historyPaging } from "./historyLookup";
import { ToolCalls } from "./toolCalls";
type ToolHandler = (tool: string, args: Record<string, any>, current: () => boolean) => Promise<string>;

export function voiceSetupError(error: unknown): string {
  const detail = error instanceof Error ? error.message : "";
  // Expo includes the native exception name in the rejection. Only speak the
  // server's known user-facing errors. Other failures retain the pairing cue.
  for (const message of [
    "DigiEye's API project has no available quota. Check API billing and limits.",
    "The voice service is busy. Try again shortly.",
    "Pair the phone with your DigiEye computer first.",
    "Pair this device first.",
    "OpenAI could not complete this request.",
    "Could not connect to DigiEye online. Check Wi-Fi or mobile data.",
  ]) {
    if (detail.includes(message)) return message;
  }
  return "Could not connect. Check Wi-Fi or mobile data and try again.";
}

export class LiveSession {
  private pc = new RTCPeerConnection({});
  private channel = this.pc.createDataChannel("oai-events");
  private stream?: MediaStream;
  private micMuted = false;
  private outputQuiet = false;
  private closed = false;
  private disposed = false;
  private closingTimeout?: ReturnType<typeof setTimeout>;
  private calls = new ToolCalls();
  private work = Promise.resolve();
  private lastSpeech = 0;
  private lastPhoneAction = 0;
  private lastAgentSpeech = 0;
  private lastCallerSpeech = 0;
  private lastProgressRequest = 0;
  private progressCommentaryDisabled = false;
  private context = new WorkingContext();
  private continuation?: string;
  private sharedCheckpoint = false;
  private segmentStarted = 0;
  private groups = 0;
  private renewalTimer?: ReturnType<typeof setTimeout>;

  private scheduleRenewal(delay:number) {
    clearTimeout(this.renewalTimer);
    this.renewalTimer = setTimeout(() => { void this.renewIfQuiet(); }, delay);
  }
  private async renewIfQuiet() {
    if (this.closed || !this.started) return;
    const elapsed = Date.now()-this.segmentStarted;
    const silence = Date.now()-Math.max(this.lastSpeech, this.lastPhoneAction, this.segmentStarted);
    if (elapsed >= 600000 && silence >= 120000 && !this.groups && !this.feedbackWork.size && !this.outputQuiet) {
      this.end("Voice session ended after inactivity.");
      return;
    }
    if (this.groups || this.feedbackWork.size || this.outputQuiet || this.micMuted || silence < 6000 || silence >= 120000) {
      this.scheduleRenewal(6000);
      return;
    }
    this.continuation = this.context.checkpoint();
    this.diagnostic?.("Continuing a long voice conversation on a new connection.");
    this.resetPeer();
    this.started = false;
    this.status("Reconnecting voice.");
    try { await this.start(); }
    catch { if (!this.closed) this.transportEnded("Voice connection lost while continuing the conversation."); }
  }
  private remember(source:"You"|"DigiEye"|"Phone",text:string,separate=false) {
    const before = this.context.sizeSinceCheckpoint;
    this.context.add(source,text,separate);
    if (before<20000 && this.context.sizeSinceCheckpoint>=20000) this.scheduleRenewal(6000);
  }
  private openingActive = false;
  private lastInputFragmentAt?: number;
  private firstReplyTimed = false;
  private stopOpening?: () => void;

  private playOpening(peer: RTCPeerConnection) {
    if (!this.opening) return;
    if (this.pc !== peer || this.closed || this.lastSpeech || this.outputQuiet || this.micMuted) return;
    this.openingActive = true;
    this.quietOutput(this.outputQuiet);
    try {
      this.stopOpening = this.opening(this.afterMemo, () => this.releaseOpening());
    } catch (error) { this.logError("opening.play",error); this.releaseOpening(); }
  }

  private releaseOpening() {
    if (!this.openingActive) return;
    this.openingActive = false;
    this.stopOpening?.();
    this.stopOpening = undefined;
    this.quietOutput(this.outputQuiet);
  }
  private cueGeneration = 0;
  private feedbackWork = new Set<string>();
  private cuePlayed = false;
  private lastCue = 0;
  private beginFeedback(key:string) {
    const idle = this.feedbackWork.size===0;
    this.feedbackWork.add(key);
    if (!idle || !this.progress) return;
    const generation=++this.cueGeneration;
    this.cuePlayed=false;
    const pulse = async () => {
      while (!this.closed && generation===this.cueGeneration && this.feedbackWork.size) {
        await Phone.waitForVoiceTimer(this.cuePlayed ? 1400 : 1100);
        if (this.closed || generation!==this.cueGeneration || !this.feedbackWork.size) return;
        const now=Date.now();
        if (this.outputQuiet || this.micMuted || now-this.lastSpeech<1200 || now-this.lastCue<3500) continue;
        this.progress?.(this.cuePlayed ? "pulse":"working");
        this.cuePlayed=true;
        this.lastCue=now;
      }
    };
    void pulse().catch(error => this.logError("feedback.timer",error));
  }
  private endFeedback(key:string) {
    if (!this.feedbackWork.delete(key) || this.feedbackWork.size) return;
    this.cueGeneration++;
    if (this.cuePlayed && !this.closed && !this.outputQuiet && !this.micMuted &&
        Date.now()-this.lastSpeech>1200 && Date.now()-this.lastCue>650) this.progress?.("returned");
  }
  private timeout?: ReturnType<typeof setTimeout>;
  private started = false;
  private previouslyStarted = false;
  private attempts: number[] = [];
  private recovering = false;
  private actionNumber = 0;
  private grace = 0;

  private peerNumber = 1;
  private history = new HistoryLookup();
  private activeActions = new Map<number,{peer:number;tool:string;call_id:string;started:number;paging?:ReturnType<typeof historyPaging>}>();
  private responseFailures = new Set<string>();
  private approvalProposal?: string;
  private completedRelocation?: {key:string;receipt:string};

  private async runPhoneTool(name:string,args:Record<string,any>,current:()=>boolean):Promise<string> {
    const relocation = name==="home_files" && (args.action==="move" || args.action==="rename");
    const key = relocation ? JSON.stringify([args.action,args.path,args.action==="move" ? args.destination_folder : args.new_name]) : undefined;
    // Live can delegate the same request under a new call ID after the user answers the approval.
    if (key && this.completedRelocation?.key===key && current() && !Phone.isPhoneLocked()) {
      this.diagnostic?.("Home action · duplicate request answered from its completion receipt.");
      return this.completedRelocation.receipt;
    }
    if (name==="phone_script" || (name==="home_files" && !["list","browse","trash","read"].includes(args.action)))
      this.completedRelocation=undefined;
    const result=await this.tool(name,args,current);
    if (key && current() && /^(Moved|Renamed) /.test(result)) {
      const receipt=JSON.stringify({status:"completed",receipt:result,next:"Report this completed change once. A second tool call or verification is unnecessary."});
      this.completedRelocation={key,receipt};
      return receipt;
    }
    return result;
  }

  private taskRetryUsed = false;
  private reportedTaskFailure = false;
  private recoveryWatch = 0;
  private awaitingTaskProgress = false;

  private taskProgress() {
    this.recoveryWatch++;
    if (!this.awaitingTaskProgress) return;
    this.awaitingTaskProgress = false;
    this.diagnostic?.("Task recovery · activity resumed");
    this.status(this.micMuted ? "Microphone muted." : "Listening");
  }

  private callerInput(words=true) {
    if (words && !this.approvalProposal) this.completedRelocation=undefined;
    this.history.reset();
    this.taskRetryUsed = false;
    this.reportedTaskFailure = false;
    this.taskProgress();
  }

  private logError(stage:string, error:unknown, context:Record<string,unknown> = {}) {
    this.diagnostic?.("Error detail · " + JSON.stringify({stage, peer:this.peerNumber, transport:this.pc.connectionState,
      actionNumber:this.actionNumber,
      pending:[...this.activeActions.entries()].slice(-5).map(([number,a])=>({number,peer:a.peer,tool:a.tool,call_id:a.call_id,...a.paging,elapsedMs:Date.now()-a.started})),
      ...context, error:errorDetails(error)}));
  }

  private transportEnded(reason: string) {
    if (this.closed) return;
    const now = Date.now();
    this.attempts = this.attempts.filter(at => now - at < 120000);
    const limit = this.previouslyStarted ? 3 : 1;
    if (this.attempts.length >= limit || (!this.previouslyStarted && !this.pc.remoteDescription)) {
      this.diagnostic?.("Voice recovery ended. " + reason);
      this.end(reason);
      return;
    }
    this.attempts.push(now);
    if (this.approvalProposal) {
      this.remember("Phone","Approval interrupted BEFORE execution. No action was taken. Reopen the phone proposal for a fresh answer: "+this.approvalProposal,true);
      this.clearApproval();
    }
    if (this.previouslyStarted) this.continuation = this.context.checkpoint();
    this.recovering = true;
    this.started = false;
    this.resetPeer();
    const peer = this.pc;
    this.status("Reconnecting voice.");
    this.progress?.("working");
    this.diagnostic?.("Voice reconnect attempt " + this.attempts.length + ". " + reason);
    void Phone.waitForVoiceTimer([700, 1800, 3500][this.attempts.length - 1]).then(async () => {
      if (!this.closed && this.pc === peer) await this.start();
    }).catch(error => {
      if (!this.closed && this.pc === peer) { this.logError("recovery.connect",error); this.transportEnded("Voice connection lost."); }
    });
  }

  private resetPeer() {
    this.completedRelocation=undefined;
    this.lastInputFragmentAt = undefined;
    this.grace++;
    this.awaitingTaskProgress=false;
    this.recoveryWatch++;
    this.responseFailures.clear();
    this.history.reset();
    this.calls.discardPending();
    this.feedbackWork.clear();
    this.cueGeneration++;
    clearTimeout(this.renewalTimer);
    this.stopOpening?.();
    this.stopOpening = undefined;
    this.openingActive = false;
    clearTimeout(this.timeout);
    this.channel.onmessage = null;
    this.channel.onerror = null;
    this.channel.onclose = null;
    this.pc.onconnectionstatechange = null;
    this.pc.ontrack = null;
    this.stream?.getTracks().forEach(track => track.stop());
    this.stream?.release();
    this.stream = undefined;
    if (this.channel.readyState === "open") {
      try { this.channel.send(JSON.stringify({type:"session.close"})); } catch (error) { this.logError("session.close.send",error); }
    }
    this.channel.close();
    this.pc.close();
    this.peerNumber++;
    this.pc = new RTCPeerConnection({});
    this.channel = this.pc.createDataChannel("oai-events");
  }

  constructor(private status: (message: string) => void, private end: (reason: string) => void, private tool: ToolHandler, private transcript: (fragment: string) => void, private journal?: (role:"You"|"DigiEye", fragment:string, separate?:boolean)=>void, private progress?:(phase:"working"|"pulse"|"returned")=>void, private afterMemo = false, private opening?:(afterMemo:boolean, unavailable:()=>void)=>()=>void, private afterMemoSpanish = false, private diagnostic?: (event: string) => void) {}
  async start() {
    const peer = this.pc;
    const channel = this.channel;
    const current = () => !this.closed && this.pc === peer;
    peer.ontrack = () => this.quietOutput(this.outputQuiet);
    this.timeout = setTimeout(() => { if (current()) { this.logError("voice.timeout","Timed out waiting for voice audio."); this.transportEnded("Voice connection timed out."); } }, this.recovering ? 12000 : 35000);
    channel.onerror = event => {
      if (!current()) return;
      this.logError("channel.error",(event as any)?.error ?? event);
      this.transportEnded("Voice connection interrupted by a data channel error.");
    };
    let malformedEvents=0;
    const handleMessage: NonNullable<typeof channel.onmessage> = event => {
      if (this.pc !== peer) return;
      const data = "data" in event ? event.data : undefined;
      let message;
      try {
        if (typeof data!=="string") throw Error("Unexpected binary voice event.");
        message = JSON.parse(data);
        if (typeof message?.type !== "string") throw Error("Voice event has no type.");
        malformedEvents=0;
      } catch {
        this.logError("channel.decode", "Invalid voice event", {characters:typeof data==="string"?data.length:undefined,consecutive:++malformedEvents});
        if (current() && malformedEvents>=3) this.transportEnded("Voice connection returned unreadable events.");
        return;
      }
      if (this.closed) {
        if (message.type === "session.closed") this.dispose();
        return;
      }
      if (message.type === "session.input_transcript.delta") {
        if (typeof message.delta !== "string" || !message.delta.length) return;
        if (/[\p{L}\p{N}]/u.test(message.delta)) {
          if (!this.firstReplyTimed) this.lastInputFragmentAt = performance.now();
          if (this.openingActive) {
            this.releaseOpening();
            this.diagnostic?.("Greeting interrupted by caller speech.");
          }
        }
        this.callerInput(/[\p{L}\p{N}]/u.test(message.delta));
        this.lastCallerSpeech = this.lastSpeech = Date.now();
        this.remember("You",message.delta ?? "");
        this.journal?.("You",message.delta ?? "");
        this.transcript(message.delta ?? "");
      } else if (message.type === "session.output_transcript.delta") {
        this.taskProgress();
        this.lastAgentSpeech = this.lastSpeech = Date.now();
        if (!this.openingActive && !this.outputQuiet) {
          if (this.lastInputFragmentAt !== undefined && /[\p{L}\p{N}]/u.test(message.delta ?? "")) {
            this.diagnostic?.("Voice timing · caller transcript to reply transcript · " + Math.round(performance.now()-this.lastInputFragmentAt) + " ms");
            this.firstReplyTimed = true;
            this.lastInputFragmentAt = undefined;
          }
          this.remember("DigiEye",message.delta ?? "");
          this.journal?.("DigiEye",message.delta ?? "");
        }
      } else if (message.type === "session.started") {
        if (!this.started) {
          this.started = true;
          this.previouslyStarted = true;
          void this.waitForAudio(peer);
        }
      } else if (message.type === "response.event" && message.event) {
        const plan="plan:"+(message.delegation_id ?? "direct");
        if (message.event.type==="response.created") this.beginFeedback(plan);
        const collected = this.calls.collect(message);
        // A caller ending the session takes precedence over this group's
        // remaining work, including any earlier action queued for approval.
        const end = collected.find(call => call.name === "end_voice");
        const calls = end ? [end] : collected;
        const response = message.event.response;
        if (message.event.type === "error" || ["response.failed","response.incomplete"].includes(message.event.type) ||
            ["incomplete","failed"].includes(response?.status)) {
          const failure = {type:message.event.type, delegation_id:message.delegation_id,
            event_id:message.event.event_id ?? message.event_id, response_id:response?.id, status:response?.status,
            status_details:response?.status_details, error:message.event.error ?? response?.error};
          this.logError("response.event",failure);
          this.endFeedback(plan);
          const failureId = response?.id ?? failure.event_id;
          if (typeof failureId === "string") {
            if (this.responseFailures.has(failureId)) return;
            if (this.responseFailures.size >= 128) this.responseFailures.delete(this.responseFailures.values().next().value!);
            this.responseFailures.add(failureId);
          }
          const detail = response?.status_details;
          this.handleFailure(detail?.error ?? failure.error ?? detail ?? message.event, true);
          return;
        }
        const terminal=["response.completed","response.done","response.cancelled","response.failed","response.incomplete"].includes(message.event.type);
        for (const call of calls) this.beginFeedback(call.call_id);
        if (terminal) this.endFeedback(plan);
        if (!calls.length) return;
        const now = Date.now();
        this.lastPhoneAction = now;
        if (this.started && this.lastCallerSpeech && !this.micMuted && !this.outputQuiet &&
            !calls.some(call=>["end_voice","audio_route","memo"].includes(call.name)) &&
            (this.lastAgentSpeech < this.lastCallerSpeech || now - this.lastAgentSpeech > 22000) &&
            !this.progressCommentaryDisabled && now - this.lastProgressRequest > 20000 && channel.readyState === "open") {
          this.lastProgressRequest = now;
          channel.send(JSON.stringify({type:"session.commentary.append",delegation_id:null,
            content:"Give one short spoken progress update in the caller’s language. Name the step you are checking for their request. Continue working; do not ask them to say continue."}));
        }
        this.groups++;
        const run = async () => {
          for (const call of calls) {
            if (!current()) return;
            const number = ++this.actionNumber;
            const action = /^[a-z_]{1,45}$/.test(call.name) ? call.name : "unknown";
            const startedAt = Date.now();
            this.taskProgress();
            const peerNumber=this.peerNumber;
            const callId=String(errorDetails({call_id:call.call_id}).call_id ?? "");
            this.activeActions.set(number,{peer:peerNumber,tool:action,call_id:callId,started:startedAt});
            this.diagnostic?.("Action " + number + " started · " + action);
            let outcome = "returned";
            let result: string;
            try {
              const args=JSON.parse(call.arguments);
              const runTool=()=>this.runPhoneTool(call.name,args,current);
              if (action==="past_conversations") this.activeActions.get(number)!.paging=historyPaging(args);
              result=action==="past_conversations" && !Phone.isPhoneLocked()
                ? await this.history.read(args,runTool,info=>this.diagnostic?.("History lookup · "+JSON.stringify({number,peer:peerNumber,call_id:callId,...info})))
                : await runTool();
            }
            catch (e) { this.logError("tool.execute",e,{action,number,peer:peerNumber, ...errorDetails({call_id:call.call_id})}); outcome = "failed"; result = e instanceof Error ? e.message : "The phone could not complete that action."; }
            finally { this.activeActions.delete(number); }
            if (/^(cancelled|canceled|declined)/i.test(result)) outcome = "cancelled";
            else if (outcome === "returned" && /^(could not|unable|unavailable|failed|error|unlock|enable DigiEye)/i.test(result)) outcome = "unavailable";
            this.diagnostic?.("Action " + number + " " + outcome + " · " + action + " · " + (Date.now()-startedAt) + " ms");
            if (outcome === "unavailable") this.logError("tool.receipt",result,{action,number,peer:peerNumber,call_id:callId});
            if (!current()) return;
            this.lastPhoneAction = Date.now();
            this.endFeedback(call.call_id);
            this.remember("Phone", call.name+" returned: "+result.slice(0,700),true);
            if (!current()) return;
            channel.send(JSON.stringify({ type: "response.item.create", item: { type: "function_call_output", call_id: call.call_id, output: result } }));
          }
          if (current()) channel.send(JSON.stringify({ type: "response.create" }));
        };
        // Independent delegations can finish while a phone workflow is awaiting Android.
        // Preserve the model’s order inside each group and serialize stateful phone work.
        const independent = calls.every(call => ["web_lookup","weather","past_conversations","audio_route","end_voice"].includes(call.name));
        const result = (independent ? run() : this.work.then(run)).catch(error => {
          this.logError("tool.reply",error);
          if (current()) this.transportEnded("Voice connection closed during a phone action.");
        });
        void result.finally(() => { this.groups--; });
        if (!independent) this.work = result;
      } else if (message.type === "session.closed") {
        this.logError("session.closed",message);
        this.transportEnded("Voice session closed unexpectedly.");
      } else if (message.type === "error" || message.type === "session.error") {
        this.logError("provider.event",message);
        this.handleFailure(message.error ?? message,false);

      }
    };
    channel.onmessage = event => {
      try { handleMessage.call(channel,event); }
      catch (error) {
        this.logError("channel.handle",error);
        if (current()) this.transportEnded("Voice connection interrupted while processing an event.");
      }
    };
    channel.onclose = () => {
      if (this.pc !== peer) return;
      if (this.closed) this.dispose();
      else { this.logError("channel.closed","Data channel closed before session end."); this.transportEnded("Voice connection closed."); }
    };
    peer.onconnectionstatechange = () => {
      if (!current()) return;
      const state = peer.connectionState;
      this.diagnostic?.("Voice transport · " + state);
      if (["failed","closed","disconnected"].includes(state)) this.logError("transport.state",state,
        {ice:peer.iceConnectionState, signaling:peer.signalingState});
      const generation = ++this.grace;
      if (state === "failed" || state === "closed") this.transportEnded("Voice connection lost.");
      else if (state === "disconnected") {
        void Phone.waitForVoiceTimer(2500).then(() => {
          if (current() && this.grace === generation && peer.connectionState === "disconnected")
            this.transportEnded("Voice connection lost.");
        }).catch(error=>{
          if (current() && this.grace===generation) { this.logError("transport.grace",error); this.transportEnded("Voice connection lost."); }
        });
      }
    };
    try { await this.negotiate(peer, current); }
    catch (error) { this.logError("voice.negotiate",error); if (current()) throw error; }
  }
  private handleFailure(error:any, responseOnly:boolean) {
    const code=typeof error?.code==="string" ? error.code.toLowerCase() : "";
    const type=typeof error?.type==="string" ? error.type.toLowerCase() : "";
    const reason=error?.reason;
    const tag=[type,code].filter(s=>/^[a-z0-9_-]{1,64}$/.test(s)).join(" · ");
    this.diagnostic?.("Voice service error · "+(tag || "unclassified"));
    // An expired commentary target does not invalidate a pending phone tool or the audio peer.
    if (!responseOnly && type==="invalid_request_error" && error.param==="delegation_id" &&
        /unknown client or decision delegation/i.test(String(error.message)) && this.channel.readyState==="open") {
      this.progressCommentaryDisabled=true;
      this.diagnostic?.("Voice commentary rejected · keeping the current connection and pending actions");
      return;
    }
    if (["conversation_already_has_active_response","response_cancel_not_active"].includes(code) ||
        ["turn_detected","client_cancelled"].includes(reason)) return;
    if ([code,type].some(v=>["invalid_api_key","authentication_error","permission_denied","insufficient_quota","billing_hard_limit_reached"].includes(v))) {
      this.end([code,type].includes("insufficient_quota") || [code,type].includes("billing_hard_limit_reached") ?
        "DigiEye's API project has no available quota. Check API billing and limits." : "Voice access needs administrator attention.");
      return;
    }
    if (!responseOnly || this.channel.readyState!=="open") {
      this.transportEnded("Voice service interrupted the conversation.");
      return;
    }
    if (!this.started || this.micMuted || this.outputQuiet) return;
    const retry=!this.taskRetryUsed && ![code,type,reason].some(v=>["content_filter","content_policy_violation"].includes(v));
    if (!retry && this.reportedTaskFailure) return;
    this.taskRetryUsed=true;
    this.reportedTaskFailure=!retry;
    this.awaitingTaskProgress=retry;
    const watch=++this.recoveryWatch;
    this.status("Task interrupted.");
    this.diagnostic?.("Task recovery · "+(retry ? "continuing on the current connection" : "reporting the unfinished step"));
    this.channel.send(JSON.stringify({type:"session.commentary.append",delegation_id:null,content:retry ?
      "A background step failed. Briefly tell the caller what you are picking up, in their language. Continue the next unfinished read-only step using the evidence already available. Check the outcome of any interrupted change and ask again before a new change." :
      "Explain briefly in the caller's language that this step could not be completed. Do not repeat the failed step. Keep listening for the caller."}));
    if (retry) {
      this.channel.send(JSON.stringify({type:"response.create"}));
      const peer=this.pc;
      void Phone.waitForVoiceTimer(12000).then(()=>{
        if (!this.closed && this.pc===peer && this.recoveryWatch===watch && !this.outputQuiet && !this.micMuted) {
          this.logError("recovery.stalled","No speech or further tool action after the response retry.");
          this.transportEnded("Voice service did not resume the interrupted task.");
        }
      }).catch(error=>{
        if (!this.closed && this.pc===peer && this.recoveryWatch===watch) {
          this.logError("recovery.timer",error);
          this.transportEnded("Voice service did not resume the interrupted task.");
        }
      });
    } else this.status("Listening");
  }
  private async negotiate(peer: RTCPeerConnection, current: () => boolean) {
    const stream = await mediaDevices.getUserMedia({ audio: true, video: false });
    if (!current()) { stream.getTracks().forEach(track => track.stop()); stream.release(); return; }
    this.stream = stream;
    this.mute(this.micMuted);
    stream.getAudioTracks().forEach(track => peer.addTrack(track, stream));
    const offer = await peer.createOffer({});
    if (!current()) return;
    await peer.setLocalDescription(offer);
    for (let i = 0; current() && peer.iceGatheringState !== "complete" && i < 100; i++) {
      await Phone.waitForVoiceTimer(50);
    }
    if (!current()) return;
    const sdp=peer.localDescription!.sdp;
    this.sharedCheckpoint = this.continuation !== undefined && !Phone.isPhoneLocked();
    const answer = JSON.parse(this.continuation !== undefined
      ? await Phone.liveRequest("session-continue", JSON.stringify({sdp,context:this.sharedCheckpoint ? this.continuation : ""}))
      : await Phone.liveRequest(this.afterMemoSpanish ? "session-after-memo-es" : this.afterMemo ? "session-after-memo" : "session", sdp));
    if (current()) await peer.setRemoteDescription({ type: "answer", sdp: answer.sdp });
  }
  private async waitForAudio(peer: RTCPeerConnection) {
    // The signaling channel can open before Android sends its first audio packet.
    // Check transport activity even in a quiet room; speech energy is not required.
    const deadline = Date.now() + 8000;
    try {
      while (!this.closed && this.pc === peer && Date.now() < deadline) {
        const stats = await peer.getStats();
        if (this.closed || this.pc !== peer) return;
        const sending = [...stats.values()].some(row => row.type === "outbound-rtp" &&
          (row.kind === "audio" || row.mediaType === "audio") && row.packetsSent > 0);
        if (sending) {
          clearTimeout(this.timeout);
          if (this.recovering) {
            this.recovering = false;
            this.diagnostic?.("Voice connection restored. Microphone is sending audio.");
            this.progress?.("returned");
          }
          if (this.continuation !== undefined && this.channel.readyState === "open" && !this.micMuted && !this.outputQuiet) {
            const hasContext = this.sharedCheckpoint && !Phone.isPhoneLocked();
            this.channel.send(JSON.stringify({type:"session.commentary.append",delegation_id:null,content:hasContext
              ? "The microphone is back. Tell the caller in one sentence where their request stands, in their language. Continue unfinished read-only work now. If the phone explicitly recorded that approval was interrupted BEFORE execution, invoke that tool now to present a fresh phone proposal. An answer to a question without an active phone proposal cannot authorize a change. Respect the latest correction, check uncertain outcomes and seek fresh consent for changes. If there is nothing pending, simply acknowledge the reconnection."
              : "Tell the caller briefly that the connection is back. You have no private checkpoint while the screen is locked. Ask what to pick up if needed."}));
            if (hasContext) this.channel.send(JSON.stringify({type:"response.create"}));
          }
          this.segmentStarted = Date.now();
          this.scheduleRenewal(8*60000);
          this.status(this.micMuted ? "Microphone muted." : "Listening");
          if (this.continuation === undefined) void this.playOpening(peer);
          return;
        }
        await Phone.waitForVoiceTimer(200);
      }
    } catch (error) { this.logError("audio.ready",error); }
    if (!this.closed && this.pc === peer) this.transportEnded("Voice connection lost before audio started.");
  }
  clearApproval() { this.approvalProposal=undefined; }
  askApproval(proposal:string, scope?:string) {
    if (this.channel.readyState !== "open") throw Error("Voice unavailable.");
    // Keep the same microphone and remote output active during review.
    const choices = scope
      ? "After describing the pending change, SAY ALL THREE choices aloud in the caller’s language before pausing: “Just once, allow the rest of the "+scope+" this conversation, or cancel?” Translate those three options naturally only when the caller is using another language."
      : "Ask if you may go ahead with this one action.";
    const content = "The original tool is still running and will resume automatically when the caller answers. Do not invoke it again to finish the approval. No change has happened yet. Match the language the caller used for this action throughout the whole question. Indicate you need permission, then briefly describe the target and effect. "
      + choices + " Do not read a heading, tool name, or task specification. For messages identify recipient, content and destination. Acknowledge completion only after the phone returns its result. "
      + JSON.stringify(proposal);
    this.channel.send(JSON.stringify({type:"session.commentary.append",delegation_id:null,content}));
    this.approvalProposal=proposal.slice(0,700);
  }
  request(text: string) {
    if (this.channel.readyState !== "open") throw Error("Wait until DigiEye is listening.");
    this.lastSpeech = Date.now();
    this.releaseOpening();
    this.callerInput();
    this.remember("You",text,true);
    this.journal?.("You",text,true);
    this.channel.send(JSON.stringify({ type: "response.item.create", item: { type: "message", role: "user", content: [{ type: "input_text", text }] } }));
    this.channel.send(JSON.stringify({ type: "response.create" }));
  }
  quietOutput(quiet: boolean) {
    this.outputQuiet = quiet;
    this.pc.getReceivers().forEach(receiver => { if (receiver.track) receiver.track.enabled = !quiet && !this.openingActive; });
  }
  mute(muted: boolean) {
    this.micMuted = muted;
    this.stream?.getAudioTracks().forEach(track => { track.enabled = !muted; });
  }
  close(immediate = false) {
    if (this.closed) return;
    this.closed = true;
    clearTimeout(this.renewalTimer);
    this.stopOpening?.();
    this.stopOpening = undefined;
    clearTimeout(this.timeout);
    this.stream?.getTracks().forEach(track => track.stop());
    this.stream?.release();
    this.quietOutput(true);
    if (immediate) { this.dispose(); return; }
    if (this.channel.readyState === "open") {
      this.closingTimeout = setTimeout(() => this.dispose(), 3000);
      try { this.channel.send(JSON.stringify({ type: "session.close" })); }
      catch (error) { this.logError("session.close.send",error); this.dispose(); }
    } else this.dispose();
  }
  private dispose() {
    if (this.disposed) return;
    this.disposed = true;
    clearTimeout(this.closingTimeout);
    this.channel.close();
    this.pc.close();
  }
}
