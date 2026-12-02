import React, { useEffect, useRef, useState } from "react";
import {  AppState, BackHandler, Modal, PermissionsAndroid, Platform, Pressable, ScrollView, Text, TextInput, Vibration, View } from "react-native";
import {SafeAreaView} from "react-native-safe-area-context";
import {StatusBar} from "expo-status-bar";
import {Action, Icon, IconName, Mark, Row, Wave} from "./voiceUI";
import {useTheme} from "./theme";
import ConversationHistory from "./ConversationHistory";
import {clean,errorDetails} from "../../server/error-details.cjs";
import {ConversationLog,saveLocalError} from "../live/history";
import AdminSetup from "./AdminSetup";
import PhoneLibrary, {Shelf} from "./PhoneLibrary";
import VoiceGuide from "./VoiceGuide";
import Phone from "../../modules/accessibility-capture";
import { endsHandsFree, endsVoice, memoCommand, requestsMemoPlayback, routeCommand, Review, ReviewGate, ReviewScope, approveGroup, reviewAnswer } from "../live/review";
import {syncAssistantName} from "../live/assistantName";
import { lessons } from "../live/help";
import {explicitMemory} from "../live/personalMemory";
import { LiveSession, voiceSetupError } from "../live/session";
import { microphone, notes, runTool, readMemo, refineMemo, transcribe } from "../live/actions";


export default function LiveScreen({ legacy }: { legacy: () => void }) {
  const {s, color, isDark} = useTheme();
  const [tab, setTab] = useState<"Setup" | "Voice" | "Library" | "Guide" | "History" | "Tools">("Setup");
  const tabRef = useRef(tab);
  tabRef.current = tab;
  const [statusTab, setStatusTab] = useState(tab);
  const [shelf, setShelf] = useState<Shelf>("Files");
  const [savedMemo, setSavedMemo] = useState(false);
  const scroll = useRef<ScrollView>(null);
  useEffect(() => {
    scroll.current?.scrollTo({y:0,animated:false});
    if (tab === "Setup") return;
    const sub = BackHandler.addEventListener("hardwareBackPress", () => {setTab(tab === "Library" || tab === "Guide" || tab === "History" ? "Tools" : "Setup"); return true;});
    return () => sub.remove();
  }, [tab]);
  const [name,setName]=useState(()=>Phone.assistantName?.() || "Digi");
  const nameRef=useRef(name);
  const routeGeneration=useRef(0);
  const updateName=(value:string)=>{nameRef.current=value;setName(value);};
  useEffect(()=>{
    let alive=true;
    const sync=async()=>{
      try {if (typeof Phone.applyAssistantName==="function" && await Phone.livePaired()) await syncAssistantName(value=>{if(alive)updateName(value);});}
      catch (error) { debugError("assistant.name.sync",error); }
    };
    void (async()=>{while(alive) {await sync(); if(alive)await Phone.waitForVoiceTimer(30000);}})();
    return ()=>{alive=false;};
  },[]);
  const [status, setStatus] = useState("Ready");
  const [typing, setTyping] = useState(false);
  const [request, setRequest] = useState("");
  const [foreground, setForeground] = useState(AppState.currentState === "active");
  const [connected, setConnected] = useState(false);
  const [active, setActive] = useState(false);
  const [handsFree, setHandsFree] = useState<"off" | "starting" | "on">("off");
  const armed = useRef(false);
  const phoneCall = useRef(false);
  const enabling = useRef(false);
  const [muted, setMuted] = useState(false);
  const [recording, setRecording] = useState(false);
  useEffect(() => {
    Phone.quickVoiceState(recording ? "memo" : active ? (muted ? "muted" : "live") : "idle");
  }, [recording, active, muted]);
  const session = useRef<LiveSession | null>(null);
  const journal = useRef<ConversationLog | null>(null);
  const memo = useRef(false);
  const changingMemo = useRef(false);
  const memoGeneration = useRef(0);
  const memoLog = useRef<ConversationLog | null>(null);
  function debugError(stage:string,error:unknown,log=journal.current ?? memoLog.current) {
    const detail="Error detail · " + JSON.stringify({stage,error:errorDetails(error)});
    if (log) log.add("Phone",detail,true); else saveLocalError("",detail);
  }
  const [review, setReview] = useState<Review | null>(null);
  const [reviewStatus, setReviewStatus] = useState("");
  const pending = useRef<Review | null>(null);
  const reviewGate = useRef(new ReviewGate());
  const transcript = useRef("");
  const heard = useRef(0);
  const mutedRef = useRef(false);
  const recentMemo = useRef<string | undefined>(undefined);
  const missingNewMemo = useRef(false);
  const playback = useRef<Promise<string> | null>(null);
  function playMemo(id?: string) {
    if (playback.current) return playback.current;
    if (!id && missingNewMemo.current) return Promise.resolve("The last recording attempt did not save audio.");
    if (Phone.isPhoneLocked() && (!recentMemo.current || (id && id !== recentMemo.current))) {
      return Promise.resolve("Unlock to play an older recording. There is no matching recording from this hands-free session.");
    }
    const target = id || (Phone.isPhoneLocked() ? recentMemo.current : "") || "";
    const live = session.current;
    live?.mute(true);
    live?.quietOutput(true);
    const result = Phone.playMemo(target, !!live).then(() => {
      journal.current?.add("Phone", "Finished playing the recorded audio.", true);
      return "Finished playing the recorded audio.";
    }).finally(() => {
      if (playback.current !== result) return;
      playback.current = null;
      if (session.current === live && !pending.current) {
        live?.mute(mutedRef.current);
        live?.quietOutput(false);
      }
    });
    playback.current = result;
    return result;
  }
  const allowedGroups = useRef(new Set<ReviewScope>());
  function ask(title: string, detail: string, spokenDetail?: string, scope?: ReviewScope): Promise<boolean> {
    const live = session.current;
    if (!live) return Promise.reject(Error("Voice is unavailable. The phone action has not started."));
    if (pending.current) return Promise.reject(Error("Another proposal is awaiting an answer. This action has not started."));
    if (reviewGate.current.waiting) return Promise.resolve(false);
    if (!Phone.batchReviews()) scope = undefined;
    if (scope && allowedGroups.current.has(scope)) return Promise.resolve(true);
    return new Promise((resolve,reject) => {
      const entry: Review = {title, detail, spokenDetail, scope, finish: (approved) => {
        if (pending.current !== entry) return;
        if (approved===false) reviewGate.current.cancelled();
        live.clearApproval();
        heard.current++;
        transcript.current = "";
        pending.current = null;
        setReview(null);
        if (approved==="interrupted") {
          journal.current?.add("Phone","Approval interrupted before execution: "+title,true);
          reject(Error("The approval was interrupted. The action did not start. Present a fresh proposal for the caller."));
          return;
        }
        journal.current?.add("Phone", approved ? "Approved: "+title : "Cancelled: "+title,true);
        resolve(approved);
      }};
      heard.current++;
      transcript.current = "";
      pending.current = entry;
      setReview(entry);
      setReviewStatus(scope ? "Say “just once,” “allow the rest” for "+scope+" this conversation, or “cancel.”" : "May I go ahead? You can say yes, no, or ask a question.");
      const proposal = title+" "+(spokenDetail ?? detail);
      journal.current?.add("Phone","Requested approval: "+title+" "+detail,true);
      try { live.askApproval(proposal,scope); }
      catch (error) { debugError("approval.present",error); setStatus("Voice approval was interrupted before the action started."); entry.finish("interrupted"); }
    });
  }
  const memoRequest = useRef<{session:LiveSession; result:Promise<string>} | null>(null);
  function requestRecording(live:LiveSession,args:Record<string,any>) {
    if (memoRequest.current?.session === live) return memoRequest.current.result;
    const result = runTool("memo",args,() => session.current === live,record,ask,armed.current);
    memoRequest.current = {session:live,result};
    const release = () => { if (memoRequest.current?.result === result) memoRequest.current = null; };
    void result.then(release,release);
    return result;
  }
  const quietForRecorder = useRef(false);
  const controlSpeech = useRef({text:"", at:0, generation:0});
  const explicitWrite = useRef<{live:LiveSession;detail:string;at:number;receipt:Promise<string>} | null>(null);
  function saveSpokenFact(live:LiveSession, fact:NonNullable<ReturnType<typeof explicitMemory>>) {
    const prior=explicitWrite.current;
    if (prior?.live===live && prior.detail===fact.detail && prior.at===controlSpeech.current.at) return prior.receipt;
    if (Phone.isPhoneLocked()) return Promise.resolve("Unlock the phone to save a personal memory.");
    const receipt=Phone.phoneAction("memory",JSON.stringify(fact)).then(result=>{
      if (session.current===live) journal.current?.add("Phone",result,true);
      return result;
    });
    explicitWrite.current={live,detail:fact.detail,at:controlSpeech.current.at,receipt};
    void receipt.catch(()=>{ if (explicitWrite.current?.receipt===receipt) explicitWrite.current=null; });
    return receipt;
  }
  function hear(fragment: string) {
    const live = session.current;
    const entry = pending.current;
    if (playback.current || !live) return;
    // Keep control phrases across a pause between “bye” and the name, including
    // when the cloud interjects. Native time also advances with the screen off.
    const speech = controlSpeech.current;
    const now = Date.now();
    speech.text = (now - speech.at > 3600 ? fragment : speech.text + fragment).slice(-500);
    speech.at = now;
    const generation = ++speech.generation;
    const route = routeCommand(speech.text);
    if (endsVoice(speech.text,nameRef.current) || (route && !entry)) {
      void Phone.waitForVoiceTimer(/^(?:bye|by|buy)[.! ]*$/i.test(speech.text.trim()) ? 1000 : 450).then(() => {
        if (generation !== speech.generation || session.current !== live || (route && pending.current !== entry)) return;
        if (route) {
          const receipt = Phone.voiceAudioRoute(route);
          journal.current?.add("Phone", receipt+" (local voice control, "+(Date.now()-now)+" ms after transcript)", true);
        } else endFromFarewell("caller transcript", endsHandsFree(speech.text));
      });
    }
    transcript.current += fragment;
    if (!entry) {
      reviewGate.current.userInput(transcript.current);
      if (memoCommand(transcript.current,nameRef.current) || memoCommand(speech.text,nameRef.current)) {
        quietForRecorder.current = true;
        live.quietOutput(true);
      }
    }
    const turn = ++heard.current;
    void Phone.waitForVoiceTimer(1200).then(() => {
      if (heard.current !== turn) return;
      const utterance = transcript.current;
      transcript.current = "";
      if (live !== session.current || pending.current !== entry) return;
      if (endsHandsFree(utterance) || endsVoice(utterance,nameRef.current)) {
        endFromFarewell("caller transcript", endsHandsFree(utterance));
        return;
      }
      if (/^(?:ask (?:me )?(?:every time|again)|revoke (?:session )?permissions|preg[uú]ntame (?:cada vez|de nuevo))[.! ]*$/i.test(utterance.trim())) {
        allowedGroups.current.clear();
        entry?.finish(false);
        journal.current?.add("Phone","Session approvals cleared.",true);
        return;
      }
      if (!entry) {
        const fact=explicitMemory(utterance);
        if (fact) {
          void saveSpokenFact(live,fact).then(receipt=>{if (receipt.startsWith("Unlock")) report(receipt);})
            .catch(error=>{debugError("memory.save",error);report("I couldn’t save that memory.");});
          return;
        }
        const command = memoCommand(utterance,nameRef.current) ?? memoCommand(speech.text,nameRef.current);
        if (requestsMemoPlayback(utterance,nameRef.current)) {
          void playMemo().then(result => { if (!result.startsWith("Finished")) report(result); }).catch(error=>{debugError("memo.play",error);report("I couldn’t play that recording.");});
        } else if (command) {
          void requestRecording(live,command).finally(() => {
            if (session.current === live && !pending.current) live.quietOutput(false);
          }).catch(error=>debugError("memo.command",error));
        } else if (quietForRecorder.current) live.quietOutput(false);
        quietForRecorder.current = false;
        return;
      }
      const answer = reviewAnswer(utterance);
      if (entry.scope && approveGroup(utterance,entry.scope)) {
        allowedGroups.current.add(entry.scope);
        journal.current?.add("Phone","Allowed for this conversation: "+entry.scope,true);
        entry.finish(true);
      } else if (answer !== undefined) entry.finish(answer);
      else if (utterance.trim() && !/[?¿]|\[unintelligible/i.test(utterance)) {
        void Phone.liveRequest("review-reply", JSON.stringify({action:entry.title+" "+entry.detail,reply:utterance.trim()}))
          .then(raw => {
            if (heard.current!==turn || session.current!==live || pending.current!==entry) return;
            const {decision} = JSON.parse(raw);
            if (decision==="approve" || decision==="decline") entry.finish(decision==="approve");
          }).catch(error=>debugError("approval.classify",error));
      }
    });
  }
  const starting = useRef<symbol | null>(null);
  const mounted = useRef(true);
  function report(message: string, spoken = message) {
    if (!mounted.current) return;
    setStatus(message);
    setStatusTab(tabRef.current);
    announce(spoken);
  }
  function announce(message: string) {
    Phone.speakStatus(message);
  }
  async function enableHandsFree(restore = false) {
    if (enabling.current || armed.current) return;
    enabling.current = true;
    setHandsFree("starting");
    try {
      if (!await Phone.livePaired()) throw Error("Pair DigiEye with the development computer first.");
      if (!(restore ? await PermissionsAndroid.check(PermissionsAndroid.PERMISSIONS.RECORD_AUDIO) : await microphone())) throw Error("Allow microphone access to enable hands-free.");
      if (!restore && Number(Platform.Version) >= 33) await PermissionsAndroid.request(PermissionsAndroid.PERMISSIONS.POST_NOTIFICATIONS);
      if (!mounted.current || AppState.currentState !== "active") throw Error("Return to DigiEye to enable hands-free.");
      await Phone.enableHandsFree();
    } catch (error) {
      debugError("wake.enable",error);
      enabling.current = false;
      setHandsFree("off");
      throw error;
    }
  }
  function restoreListener() {
    if (Phone.handsFreeWanted() && !session.current && !memo.current) {
      void enableHandsFree(true).catch(() => setStatus("Hands-free needs attention. Check microphone access in setup."));
    }
  }
  function disableHandsFree() {
    Phone.rememberHandsFree(false);
    recentMemo.current = undefined;
    armed.current = false;
    enabling.current = false;
    Phone.disableHandsFree();
    setHandsFree("off");
    stop("Hands-free and voice off.");
  }
  function endFromFarewell(source: string, disableWake: boolean) {
    if (!session.current) return;
    journal.current?.add("Phone", "Ending voice session · " + source, true);
    if (armed.current && disableWake) disableHandsFree();
    else stop();
  }
  function stop(message = "Microphone off.", announce = true, rearm = true) {
    Phone.stopOutput();
    playback.current = null;
    heard.current++;
    transcript.current = "";
    pending.current?.finish("interrupted");
    reviewGate.current = new ReviewGate();
    allowedGroups.current.clear();
    mutedRef.current = false;
    quietForRecorder.current = false;
    controlSpeech.current = {text:"",at:0,generation:0};
    const previous = session.current;
    session.current = null;
    starting.current = null;
    const transportFailure = /^Voice (connection|session closed unexpectedly|service (?:reported|interrupted|did not resume))/.test(message);
    previous?.close(transportFailure || !rearm);
    const farewell=announce && !!previous && (message==="Microphone off." || message==="Hands-free and voice off.");
    const generation=routeGeneration.current;
    if (farewell) {
      void Phone.voiceCue("bye").catch(error=>debugError("audio.cue",error)).finally(()=>{
        if (generation===routeGeneration.current) Phone.voiceAudioRoute("end");
      });
    } else if (previous) Phone.voiceAudioRoute("end");
    journal.current?.finish();
    journal.current = null;
    setTyping(false);
    setRequest("");
    setConnected(false);
    setActive(false);
    setMuted(false);
    if (armed.current && rearm) {
      void Phone.handsFreeMode("wake").catch(error => {
        debugError("wake.restore",error);
        armed.current = false; setHandsFree("off"); setStatus("Reopen DigiEye to resume hands-free.");
        void Phone.voiceCue("error").catch(error=>debugError("cue.error",error));
      });
      if (message === "Microphone off.") message = `Say “Hey ${nameRef.current}” whenever you need me.`;
      else if (transportFailure || message === "Voice session ended after inactivity.") {
        message += ` Say Hey ${nameRef.current} to try again.`;
      }
    }
    if (farewell) {
      setStatus(message);
    } else if (transportFailure) {
      setStatus(message);
      void Phone.voiceCue("error").catch(error=>debugError("audio.cue",error));
    } else if (announce) report(message); else setStatus(message);
  }
  async function record(seconds?:number, resumeVoice = true) {
    if (changingMemo.current) return "Recording control is busy.";
    changingMemo.current = true;
    try { return await changeMemo(seconds, resumeVoice); }
    catch (error) {
      debugError("memo.record",error);
      memoLog.current?.add("Phone", "Recording could not be completed.", true);
      memoLog.current?.finish();
      memoLog.current = null;
      if (!memo.current && !session.current && armed.current) {
        await Phone.handsFreeMode("wake");
        report("The recorder couldn’t start. You can try again.");
      }
      throw error;
    }
    finally { changingMemo.current = false; }
  }
  async function changeMemo(seconds: number | undefined, resumeVoice: boolean) {
    if (memo.current) {
      memoGeneration.current++;
      const resume = resumeVoice && !phoneCall.current && !!memoLog.current && mounted.current && (armed.current || AppState.currentState === "active");
      const saved = JSON.parse(await Phone.finishMemo().finally(() => { memo.current = false; setRecording(false); }));
      const result: string = saved.message;
      memoLog.current?.add("Phone", result, true);
      memoLog.current?.finish();
      memoLog.current = null;
      setSavedMemo(true);
      missingNewMemo.current = false;
      recentMemo.current = saved.id;
      if (saved.id && Phone.autoTranscribe?.()) void refineMemo(saved.id).catch(error => {
        debugError("memo.transcribe",error);
        if (mounted.current) setStatus("Recording saved. Bilingual transcription can be retried.");
      });
      if (resume) {
        setStatus(result);
        void start(false, saved.id, !!saved.endedInSpanish);
      } else {
        if (armed.current) await Phone.handsFreeMode("wake");
        if (!resumeVoice || phoneCall.current) setStatus(result); else report(result);
      }
      return result;
    }
    missingNewMemo.current = true;
    recentMemo.current = undefined;
    const canCapture = () => !phoneCall.current && mounted.current && (armed.current || AppState.currentState === "active");
    if (!canCapture()) throw Error("Open DigiEye and enable hands-free to record with the screen off.");
    if (!await microphone()) throw Error("Microphone permission is needed to record.");
    if (armed.current) await Phone.handsFreeMode("memo");
    memoLog.current = journal.current;
    journal.current = null;
    stop("Preparing to record.", false, false);
    if (!canCapture()) throw Error("Recording cancelled.");
    const result = await Phone.startMemo();
    if (!canCapture()) { await Phone.stopMemo(); throw Error("Recording stopped."); }
    memo.current = true;
    memoLog.current?.add("Phone", "Recording started.", true);
    const generation = ++memoGeneration.current;
    setRecording(true);
    setStatus(result);
    Vibration.vibrate(100);
    if (seconds) void Phone.waitForVoiceTimer(seconds * 1000).then(() => {
      if (mounted.current && memo.current && memoGeneration.current === generation) {
        void record().catch(() => report("I couldn’t save the recording."));
      }
    });
    return result;
  }
  async function start(fromWake = false, justSaved?:string, afterMemoSpanish = false, wakeDetail?:string) {
    if (phoneCall.current) return;
    if (session.current) { if (!fromWake) stop(); return; }
    if (memo.current || starting.current) {
      if (fromWake && armed.current && !memo.current && !session.current) void Phone.handsFreeMode("wake").catch(error=>{debugError("wake.restore",error);setStatus("Reopen DigiEye to resume hands-free.");});
      return;
    }
    const requestedAt = performance.now();
    const ticket = Symbol();
    starting.current = ticket;
    let live: LiveSession | undefined;
    try {
      if (!await Phone.livePaired()) { report("Pair this phone with the DigiEye development computer first."); return; }
      if (!await microphone()) { report("Microphone permission is needed to talk."); return; }
      if (starting.current !== ticket) return;
      if (phoneCall.current || !mounted.current || (AppState.currentState !== "active" && !armed.current) || (fromWake && !armed.current)) return;
      if (armed.current) await Phone.handsFreeMode("conversation");
      if (starting.current !== ticket || phoneCall.current || (fromWake && !armed.current)) return;
      routeGeneration.current++;
      const initialRoute = Phone.voiceAudioRoute("start");
      const log = new ConversationLog(() => {if (mounted.current) setStatus("Conversation history could not sync. Check the phone’s internet connection.");});
      journal.current = log;
      log.add("Phone","Conversation audio · "+initialRoute,true);
      if (fromWake && wakeDetail) log.add("Phone",wakeDetail,true);
      live = new LiveSession(message => {
        if (session.current !== live) return;
        if (message === "Reconnecting voice." || message === "Task interrupted.") {
          if (message === "Reconnecting voice.") setConnected(false);
          pending.current?.finish("interrupted");
          allowedGroups.current.clear();
          reviewGate.current = new ReviewGate();
          heard.current++;
          transcript.current = "";
          controlSpeech.current.generation++;
          controlSpeech.current.text = "";
        }
        if (message === "Listening" || message === "Microphone muted.") setConnected(true);
        if (message === "Listening" || message === "Reconnecting voice." || message === "Task interrupted.") setStatus(message);
        else report(message);
      }, reason => { if (session.current === live) { log.add("Phone",reason,true); stop(reason); } },
        async (name, args, current) => {
          if (name==="assistant_name") {
            if (!args.name) return "My spoken name is "+nameRef.current+".";
            if (Phone.isPhoneLocked()) return "Unlock the phone to change the assistant name.";
            const saved=await syncAssistantName(updateName,String(args.name));
            return "Assistant name saved. Say Hey "+saved+" to start and Bye "+saved+" to finish.";
          }
          if (name==="past_conversations") args={...args,before:log.started,exclude:log.id};
          if (name==="memory" && args.action==="save" && live) {
            const fact = Date.now()-controlSpeech.current.at<6500 ? explicitMemory(controlSpeech.current.text) : undefined;
            if (fact) return saveSpokenFact(live,fact);
          }
          if (name === "end_voice") {
            const switchOff = endsHandsFree(transcript.current) || (args.disable_wake && endsHandsFree(controlSpeech.current.text));
            if (current() && session.current === live) endFromFarewell("agent end_voice", !!switchOff);
            return "Voice ended.";
          }
          if (name === "memo" && args.action === "play" && current()) return playMemo(args.id);
          if (playback.current) return "Playing the saved audio. Other phone actions are paused.";
          if (name === "memo" && args.action === "cloud_transcribe" && armed.current && Phone.isPhoneLocked() &&
              recentMemo.current && (!args.id || args.id === recentMemo.current)) {
            return transcribe(current,ask,true,recentMemo.current);
          }
          if (recentMemo.current && name === "memo" && ["review","transcribe"].includes(args.action) &&
              (!args.id || args.id === recentMemo.current) && current()) {
            return readMemo(recentMemo.current);
          }
          const startedAt = Date.now();
          try {
            if (justSaved && armed.current && current() && name === "home_files" && args.action === "create_file" &&
                typeof args.path === "string" && !args.path.includes("/") && Phone.isPhoneLocked()) {
              const receipt = await Phone.phoneAction("home_files", JSON.stringify(args));
              log.add("Phone",receipt,true);
              return receipt;
            }
            let grantedScope:ReviewScope|undefined;
            const reviewAction:typeof ask = async (title,detail,spoken,scope) => {
              const approved=await ask(title,detail,spoken,scope);
              if (approved && scope && Phone.batchReviews() && allowedGroups.current.has(scope)) grantedScope=scope;
              return approved;
            };
            const result = name === "memo" && args.action === "record" && live
              ? await requestRecording(live,args)
              : await runTool(name, args, current, record, reviewAction, armed.current, summary=>log.add("Phone",summary,true), async approved => {
                if (!live || session.current !== live || !current()) return "Call cancelled before dialing.";
                // Release WebRTC capture AND playout before Telecom starts its call audio.
                live.close(true);
                let dispatched = false;
                try {
                  Phone.stopOutput();
                  Phone.voiceAudioRoute("end");
                  log.add("Phone","Released Moto voice audio before dialing.",true);
                  const receipt = await Phone.phoneAction("communicate",JSON.stringify(approved));
                  dispatched = true;
                  log.add("Phone",receipt,true);
                  return receipt;
                } catch (error) {
                  debugError("call.dispatch",error,log);
                  throw error;
                } finally {
                  if (session.current === live) stop(dispatched ? "Phone call requested." : "Couldn’t start the phone call.",false,!dispatched && !phoneCall.current);
                }
              });
            if (name === "web_lookup" || name === "weather") {
              const data = JSON.parse(result);
              const sources = Array.isArray(data.sources) ? data.sources : [];
              if (sources.length) log.add("Phone","Web sources ("+((Date.now()-startedAt)/1000).toFixed(1)+" s): "+sources.map((s:{url?:string;title:string})=>s.url || s.title).join(" "),true);
            }
            if (["device_api","battery"].includes(name)) log.add("Phone", "Read Android "+name+" information.",true);
            if (name==="group_ringtone" || (name==="ringtones" && args.action==="assign") || name==="communicate" ||
                (name==="contact" && ["add","update"].includes(args.action)) || name === "audio_route" || (name === "home_files" && ["create_file","create_folder","move","delete","restore","replace_file","rename"].includes(args.action)) || (name === "memory" && args.action !== "recall")) log.add("Phone",result,true);
            return grantedScope ? result+"\nThe caller authorized "+grantedScope+" for this conversation. Continue separately requested actions of this type without asking again." : result;
          } catch (error) {
            log.add("Phone", error instanceof Error ? clean(error.message).slice(0,320) : "The phone action failed.", true);
            throw error;
          }
        }, hear, (role, text, separate) => log.add(role,text,separate), phase => {
          if (session.current !== live || pending.current || mutedRef.current || playback.current || memo.current) return;
          void Phone.voiceCue(phase).catch(error=>debugError("audio.cue",error));
          if (phase==="working") log.add("Phone","Working cue",true);
        }, !!justSaved, (afterMemo, unavailable) => {
          const id = log.id;
          let released = false;
          const release = () => {
            if (released) return;
            released = true;
            listener.remove();
            Phone.stopVoiceGreeting(id);
          };
          const listener = Phone.addListener("onVoiceGreeting", event => {
            if (released || event.id !== id) return;
            if (event.phase === "playing") {
              const timing = "Voice timing · start to greeting playback · " + Math.round(performance.now()-requestedAt) + " ms";
              log.add("Phone",timing,true);
              if (__DEV__) console.info(timing);
              log.add("Phone", afterMemoSpanish ? "Listo. ¿Quieres escuchar la grabación o revisar el texto?" : afterMemo ? "Saved. Want to review it or make it into a file?" : "Hi! How can I help?", true);
            } else if (event.phase === "route") {
              log.add("Phone","Greeting playback route · "+event.detail,true);
            } else {
              if (event.phase === "error") debugError("opening.play", event.detail);
              release();
              unavailable();
            }
          });
          try { Phone.startVoiceGreeting(id, afterMemoSpanish ? "memo-es" : afterMemo ? "memo" : "welcome"); }
          catch (error) { release(); throw error; }
          void Phone.waitForVoiceTimer(8500).then(() => {
            if (!released) { debugError("opening.timeout","Greeting did not finish."); release(); unavailable(); }
          });
          return release;
        },afterMemoSpanish, event => log.add("Phone",event,true));
      session.current = live;
      setActive(true);
      setStatus("Connecting voice.");
      if (!justSaved) void Phone.voiceCue("welcome").catch(error=>debugError("audio.cue",error));
      if (session.current===live) await live.start();
    } catch (error) { if (!live || session.current === live) { debugError("voice.start",error); stop(voiceSetupError(error)); } }
    finally {
      if (starting.current === ticket) starting.current = null;
      if (fromWake && !starting.current && !session.current && armed.current && !phoneCall.current && !changingMemo.current && !memo.current)
        void Phone.handsFreeMode("wake").catch(error=>{debugError("wake.restore",error);setStatus("Hands-free needs microphone access.");});
    }
  }
  const wakeStart = useRef(start);
  wakeStart.current = start;
  const shortcut = useRef(start);
  shortcut.current = async () => {
    if (AppState.currentState === "active" && Phone.takeQuickStart()) {
      if (!session.current && !memo.current && !phoneCall.current) await start();
      return;
    }
    if (!Phone.takeLiveShortcut()) return;
    if (playback.current) { Phone.stopOutput(); return; }
    if (memo.current) { await record().catch(() => report("Unable to save the recording.")); return; }
    await start();
  };
  useEffect(() => {
    mounted.current = true;
    Phone.setLivePrimary(true);

    const sub = AppState.addEventListener("change", state => {
      setForeground(state === "active");
      if (state === "active") {
        restoreListener();
        session.current?.mute(!!playback.current || mutedRef.current);
        session.current?.quietOutput(!!playback.current);
        void shortcut.current();
      }
      if (state === "background") {
        if (session.current && !armed.current) stop("Voice paused. Return to DigiEye to resume.");
        if (memo.current && !armed.current) void record().catch(() => report("Recording could not be saved."));
      }
    });
    const finished = Phone.addListener("onMemoFinished", () => {
      if (memo.current) void record().catch(() => report("I couldn’t save the recording."));
    });
    const trigger = Phone.addListener("onTriggerCapture", () => { if (playback.current || memo.current || AppState.currentState === "active") void shortcut.current(); });
    const hands = Phone.addListener("onHandsFree", ({kind, detail}) => {
      if (kind === "quickAction") {
        if (phoneCall.current || memo.current) return;
        if (detail === "start" && armed.current && !session.current && !starting.current)
          void wakeStart.current(true, undefined, false, "Started from accessibility shortcut");
        else if (detail === "end" && session.current) stop();
        else if (detail === "mute" || detail === "unmute") changeMic(detail === "mute");
      } else if (kind === "call") {
        phoneCall.current = true;
        if (session.current) stop("Phone call", false, false);
        if (memo.current) void record().catch(() => report("Couldn’t save the interrupted memo."));
      } else if (kind === "callEnded") {
        phoneCall.current = false;
      } else if (kind === "callError") {
        report(detail);
      } else if (kind === "ready" && enabling.current) {
        armed.current = true;
        enabling.current = false;
        setHandsFree("on");
        Phone.rememberHandsFree(true);
        setStatus(`Say “Hey ${nameRef.current}” to talk.`);
      } else if (kind === "saveMemo" && memo.current) {
        void record().catch(() => report("I couldn’t save the recording."));
      } else if (kind === "wake" && armed.current) {
        void wakeStart.current(true,undefined,false,detail);
      } else if (kind === "off" || kind === "error") {
        recentMemo.current = undefined;
        phoneCall.current = false;
        const wasEnabled = armed.current || enabling.current;
        armed.current = false;
        enabling.current = false;
        setHandsFree("off");
        if (wasEnabled) stop(detail || "Hands-free is off.");
        if (memo.current) void record().catch(() => report("I couldn’t save the recording."));
      }
    });
    const route = Phone.addListener("onPrivateAudioLost", () => {
      if (armed.current || enabling.current) {
        // Pause private audio now. Only an explicit off action forgets the wake preference.
        armed.current = false;
        enabling.current = false;
        setHandsFree("off");
        recentMemo.current = undefined;
        Phone.disableHandsFree();
      }
      stop("Headphones disconnected. Reopen DigiEye to resume hands-free.", false, false);
      if (memo.current) void record(undefined, false).catch(() => setStatus("Recording could not be saved."));
    });
    Phone.startListening();
    // A React reload can happen with the screen off. Reattach to the existing
    // foreground service without asking Android to start a new microphone.
    const mode = Phone.attachHandsFree();
    if (__DEV__) console.info("DigiEye attached to listener", mode);
    if (mode !== "off" && mode !== "stopping") {
      const ready = ["wake","conversation","memo","call"].includes(mode);
      armed.current = ready;
      enabling.current = !ready;
      phoneCall.current = mode === "call";
      setHandsFree(ready ? "on" : "starting");
      if (mode === "conversation" && !session.current) void Phone.handsFreeMode("wake").catch(error=>debugError("wake.restore",error));
    }
    if (AppState.currentState === "active") { restoreListener(); void shortcut.current(); }
    return () => {
      pending.current?.finish("interrupted");
      mounted.current = false; Phone.quickVoiceState("idle"); Phone.stopOutput();
      Phone.detachHandsFree();
      finished.remove(); hands.remove();
      const wasArmed = armed.current;
      armed.current = false; enabling.current = false;
      const restoreWake = () => {
        if (wasArmed && Phone.handsFreeWanted()) void Phone.handsFreeMode("wake").catch(error=>debugError("wake.restore",error));
      };
      sub.remove(); trigger.remove(); route.remove(); Phone.stopListening();
      if (session.current) Phone.voiceAudioRoute("end");
      journal.current?.finish(); journal.current = null;
      session.current?.close(); session.current = null;
      if (memo.current) {
        const log = memoLog.current;
        memo.current = false;
        void Phone.stopMemo().then(result => log?.add("Phone",result,true)).finally(() => {log?.finish(); restoreWake();}).catch(error=>debugError("memo.stop",error,log));
      } else restoreWake();
    };
  }, []);
  function invoke(action: () => unknown) {
    return () => {void Promise.resolve().then(action).catch(e => {debugError("phone.action",e);report(e instanceof Error ? e.message : "Action failed.");});};
  }
  const recordMemo = invoke(record);
  const readCurrent = invoke(async () => report(await notes({action:"read"})));
  const convertMemo = invoke(async () => report(await transcribe(() => mounted.current, undefined, true)));
  function changeMic(next: boolean) {
    if (!session.current || mutedRef.current === next) return;
    mutedRef.current = next;
    session.current.mute(next || !!playback.current);
    setMuted(next);
    setStatus(next ? "Microphone muted." : "Listening");
    journal.current?.add("Phone", next ? "Conversation microphone muted." : "Conversation microphone unmuted.", true);
    void Phone.voiceCue(next ? "mute" : "unmute").catch(error => debugError("audio.cue", error));
  }
  const openFiles = invoke(async () => {
    setShelf("Files"); setTab("Library");
    announce(await Phone.phoneAction("home_files", JSON.stringify({action:"list", path:""})));
  });
  const openGuide = () => {
    setTab("Guide");
    if (!active && !recording) announce("Choose Talk to DigiEye. You can interrupt my greeting. Tell me what you need. " + lessons.overview);
  };
  const wakeLabel = handsFree === "off" ? `Enable Hey ${name} across apps` : handsFree === "starting" ? "Preparing hands-free" : "Turn off hands-free";
  const wakeDisabled = handsFree === "starting" || (handsFree === "off" && (active || recording));
  const voiceTitle = recording ? "Recording memo" : active ? muted ? "Microphone muted" : !connected ? "Connecting" : "In conversation" :
    handsFree === "on" ? `Say “Hey ${name}”` : "Ready to talk";
  const primary = recording ? "Stop and save recording" : active ? "End voice session" : "Talk to DigiEye";
  const primaryAction = recording ? recordMemo : invoke(start);
  const lastMessage = !["Ready","Listening","Connecting voice.","Microphone muted."].includes(status);
  const controls = active && <View style={s.group}>
    <Row label={muted ? "Unmute microphone" : "Mute microphone"} icon={muted ? "mic" : "mic-off"} action={() => changeMic(!mutedRef.current)}/>
    <View style={s.divider}/><Row label="Use speakerphone" icon="volume-2" action={()=>report(Phone.voiceAudioRoute("speaker"))}/>
    <View style={s.divider}/><Row label="Use earpiece" icon="phone" action={()=>report(Phone.voiceAudioRoute("earpiece"))}/>
    <View style={s.divider}/><Row label="Type a request" icon="edit-3" action={() => {setTab("Voice"); setTyping(true);}}/>
  </View>;
  const tabs: {page:"Setup" | "Voice" | "Tools"; label:string; icon:IconName}[] = [
    {page:"Setup",label:"Setup",icon:"sliders"},{page:"Voice",label:"Conversation",icon:"mic"},{page:"Tools",label:"Tools",icon:"grid"},
  ];
  return <SafeAreaView style={s.fill}>
    <StatusBar style={isDark ? "light" : "dark"} />
    <View style={s.header}>
      <View style={s.brand}><Mark/><Text style={s.brandText}>DigiEye</Text></View>
      <Text style={s.description}>On this phone</Text>
    </View>
    <ScrollView ref={scroll} style={s.grow} contentContainerStyle={s.page} keyboardShouldPersistTaps="handled">
      {tab === "Voice" ? <>
        <View style={s.hero}>
          <View style={{flexDirection:"row",gap:8,alignItems:"center"}}>
            <View style={{width:8,height:8,borderRadius:4,backgroundColor:recording ? "#FFA3A0" : handsFree === "on" || active ? "#A9E1BD" : "#C1ACC9"}}/>
            <Text style={s.heroLabel}>{recording ? "Recorder on" : active ? !connected ? "Connecting voice." : muted ? "Microphone muted." : "Listening" : handsFree === "on" ? "Hands-free on" : "Microphone off"}</Text>
          </View>
          <Text accessibilityRole="header" style={s.heroTitle}>{voiceTitle}</Text>
          <Wave quiet={muted}/>
          <Action label={primary} icon={recording || active ? "square" : "mic"} action={primaryAction} disabled={handsFree === "starting"}/>
        </View>
        {controls}
        {active && typing && <View style={s.stack}>
          <TextInput accessibilityLabel="Request" placeholder="Your request" placeholderTextColor={color.quiet} autoFocus multiline
            value={request} onChangeText={setRequest} style={s.input}/>
          <Action label="Submit request" icon="arrow-up" disabled={!request.trim()} action={invoke(() => {
            reviewGate.current.userInput(request.trim()); session.current?.request(request.trim()); setTyping(false); setRequest("");
          })}/>
        </View>}
        {lastMessage && statusTab === "Voice" && <Text selectable style={[s.body,s.detailBox]}>{status}</Text>}
        {savedMemo && !active && !recording && <Action label="Request cloud transcription" icon="file-text" action={convertMemo}/>}
        <Pressable accessibilityRole="switch" accessibilityLabel={wakeLabel}
          accessibilityState={{checked:handsFree === "on", disabled:wakeDisabled}} disabled={wakeDisabled}
          onPress={handsFree === "off" ? invoke(enableHandsFree) : disableHandsFree}
          style={({pressed}) => [s.group,s.row,{paddingVertical:13},pressed && s.pressed,wakeDisabled && s.disabled]}>
          <View style={[s.iconBox,{backgroundColor:color.green}]}><Icon name="radio" tint={color.teal}/></View>
          <View style={s.grow}><Text style={s.rowTitle}>Hey {name}</Text><Text style={s.description}>Hands-free across apps</Text></View>
          <Text style={s.toggle}>{handsFree === "on" ? "On" : handsFree === "starting" ? "Starting" : "Off"}</Text>
        </Pressable>
        <View style={s.stack}><Text accessibilityRole="header" style={s.sectionTitle}>Quick actions</Text>
          <View style={s.group}>
            <Row label="Record a memo" icon="mic" accent={color.blush} action={recordMemo} disabled={recording}/>
            <View style={s.divider}/><Row label="Explore DigiEye Home" icon="folder" action={openFiles} disabled={recording}/>
            <View style={s.divider}/><Row label="Read current note" icon="file-text" accent={color.green} action={readCurrent} disabled={recording}/>
            <View style={s.divider}/><Row label="How to use DigiEye" icon="book-open" accent={color.blush} action={openGuide}/>
          </View>
        </View>
      </> : <>
        {(active || recording) && <View style={s.stack}>
          <Action label={primary} icon="square" dark action={primaryAction}/>
          {active && <Row label={muted ? "Unmute microphone" : "Mute microphone"} icon={muted ? "mic" : "mic-off"} action={() => changeMic(!mutedRef.current)}/>}
        </View>}
        {lastMessage && statusTab === tab && <Text selectable style={[s.body,s.detailBox]}>{status}</Text>}
        {tab === "Setup" && <AdminSetup name={name} saveName={value=>syncAssistantName(updateName,value)} handsFree={handsFree} busy={active || recording} report={report}
          toggleWake={handsFree === "off" ? invoke(enableHandsFree) : disableHandsFree} openConversation={() => setTab("Voice")} openCompanion={() => setTab("History")} guide={() => setTab("Guide")}/>}
        {tab === "Library" && <PhoneLibrary announce={announce} shelf={shelf} changeShelf={setShelf} active={active} recording={recording}
          report={report} play={id => invoke(() => playMemo(id))()} stopPlayback={() => Phone.stopOutput()} record={recordMemo} transcribe={convertMemo} readCurrent={readCurrent}/>}
        {tab === "History" && <ConversationHistory/>}
        {tab === "Guide" && <VoiceGuide name={name} report={announce} canSpeak={!active && !recording}/>}
        {tab === "Tools" && <>
          <Text accessibilityRole="header" style={s.heading}>Admin tools</Text>
          <View style={s.group}>
            <Row label="Conversations" description="Review voice transcripts and pair your admin browser." icon="message-circle" action={()=>setTab("History")}/>
            <View style={s.divider}/><Row label="Spoken lessons" description="Preview the examples DigiEye can teach by voice." icon="book-open" action={() => setTab("Guide")}/>
            <View style={s.divider}/><Row label="Device library" description="Open files, notes and recordings on this phone." icon="layers" action={() => setTab("Library")}/>
            <View style={s.divider}/><Row label="Original DigiEye controls" description="Open the earlier version of DigiEye." icon="archive"
              disabled={active || recording || handsFree !== "off"} action={() => {Phone.setLivePrimary(false); legacy();}}/>
          </View>
        </>}
      </>}
    </ScrollView>
    <View style={s.nav}>
      {tabs.map(({label,icon,page}) => {
        const selected = tab === page || (page === "Tools" && (tab === "Library" || tab === "Guide" || tab === "History"));
        return <Pressable key={page} accessibilityRole="tab" accessibilityLabel={label}
          accessibilityState={{selected}} onPress={() => setTab(page)} style={s.tab}>
          <View style={[s.tabIcon,selected && {backgroundColor:color.lilac}]}><Icon name={icon} size={20}/></View>
          <Text style={[s.tabText,selected && s.selectedText]}>{label}</Text>
        </Pressable>;
      })}
    </View>
    <Modal visible={!!review && foreground} transparent={false} onRequestClose={() => review?.finish(false)}>
      <SafeAreaView style={s.fill}><ScrollView contentContainerStyle={[s.page,{paddingTop:26}]}>
        <View style={s.brand}><Mark/><Text style={s.brandText}>DigiEye</Text></View>
        <Text style={s.description}>Your permission is needed</Text>
        <Text accessibilityRole="header" style={s.heading}>{review?.title}</Text>
        <View style={s.context}><Text selectable style={s.body}>{review?.detail}</Text></View>
        <Text style={s.body}>{reviewStatus}</Text>
        <Action label="Cancel action" icon="x" dark action={() => review?.finish(false)}/>
        {review?.scope && <Action label={"Allow "+review.scope+" this conversation"} icon="layers" action={() => {
          if (review.scope) {
            allowedGroups.current.add(review.scope);
            journal.current?.add("Phone","Allowed for this conversation: "+review.scope,true);
          }
          review.finish(true);
        }}/>}
        <Action label="Allow once" icon="check" action={() => review?.finish(true)}/>
      </ScrollView></SafeAreaView>
    </Modal>
  </SafeAreaView>;
}
