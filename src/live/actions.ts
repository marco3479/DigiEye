import { Alert, PermissionsAndroid as P } from "react-native";
import Phone from "../../modules/accessibility-capture";
import { accessGroups } from "./access";
import { lesson } from "./help";
import { editNote, NoteCommand, storeTranscript } from "./notes";

import { RequestReview, spokenNumber } from "./review";

let writes = Promise.resolve();
export function notes(command: NoteCommand | { transcript: string }) {
  const result = writes.then(async () => {
    const book = JSON.parse(await Phone.readNotes());
    const message = "transcript" in command ? storeTranscript(book, command.transcript) : editNote(book, command);
    await Phone.saveNotes(JSON.stringify(book));
    return message;
  });
  writes = result.then(() => {}, () => {});
  return result;
}
export function approve(title: string, detail: string) {
  return new Promise<boolean>(resolve => Alert.alert(title, detail, [
    { text: "Cancel", style: "cancel", onPress: () => resolve(false) },
    { text: "Confirm", onPress: () => resolve(true) },
  ], { cancelable: true, onDismiss: () => resolve(false) }));
}
export async function microphone() {
  if (await P.check(P.PERMISSIONS.RECORD_AUDIO)) return true;
  return (await P.request(P.PERMISSIONS.RECORD_AUDIO)) === P.RESULTS.GRANTED;
}
async function permission(value: Parameters<typeof P.check>[0]) {
  if (await P.check(value)) return;
  const group = accessGroups.find(group => group.permissions.some(item => item === value));
  const location = group ? "Phone tasks → " + group.label : "Phone tasks";
  throw Error("Android permission needed. In DigiEye Setup, open " + location + " and allow access, then try again.");
}
const pendingTranscripts = new Map<string,Promise<string>>();
export function refineMemo(id:string) {
  const pending = pendingTranscripts.get(id);
  if (pending) return pending;
  const task = (async () => {
    const {text} = JSON.parse(await Phone.liveRequest("transcribe", JSON.stringify({id})));
    if (typeof text !== "string" || !text.trim()) throw Error("No speech was transcribed.");
    await Phone.phoneAction("store_memo_transcript", JSON.stringify({id,text}));
    return text as string;
  })().finally(() => pendingTranscripts.delete(id));
  pendingTranscripts.set(id,task);
  return task;
}
export async function readMemo(id?:string) {
  const memo = JSON.parse(await Phone.phoneAction("selected_memo",JSON.stringify({id})));
  if (!memo.hasCloudTranscript && Phone.autoTranscribe?.()) {
    try { return await refineMemo(memo.id); }
    catch { return "The recording is saved. Cloud transcription is unavailable right now. Offer to retry or read the rough offline draft if requested."; }
  }
  if (!memo.hasTranscript && !memo.hasCloudTranscript) return "There is no on-device transcript. You can request bilingual cloud transcription.";
  const text = await Phone.phoneAction("memo_transcript",JSON.stringify({id:memo.id}));
  return memo.hasCloudTranscript ? text : "Rough offline draft from an English recognizer; names and Spanish can be wrong. Offer bilingual cloud transcription before quoting it: "+text;
}
export async function transcribe(current: () => boolean, review: RequestReview = approve, cloud = false, id?: string) {
  const memo = JSON.parse(await Phone.phoneAction("selected_memo", JSON.stringify({id})));
  if (!cloud) return current() ? readMemo(memo.id) : "Session ended.";
  if (!current() || (!Phone.autoTranscribe?.() && !await review("Transcribe recording?", "Send the recording from " + memo.recorded + " to OpenAI for a bilingual transcript.")) || !current()) return "Transcription cancelled.";
  try {
    const text = memo.hasCloudTranscript ? await Phone.phoneAction("memo_transcript",JSON.stringify({id:memo.id})) : await refineMemo(memo.id);
    return current() ? notes({transcript:text}) : "Transcript saved with the recording.";
  } catch (error) { if (error instanceof Error && error.message==="No speech was transcribed.") return error.message; throw error; }
}
export async function runTool(name: string, a: Record<string, any>, current: () => boolean, record: (seconds?:number) => Promise<string>, review: RequestReview = approve, handsFree = false, timing?:(summary:string)=>void, placeCall?:(args:Record<string,any>)=>Promise<string>): Promise<string> {
  const native = (op: string, args = a) => {
    if (!current()) throw Error("Session ended.");
    return Phone.phoneAction(op, JSON.stringify(args));
  };
  const locked = Phone.isPhoneLocked();
  const newContent = handsFree && ((name === "memo" && a.action === "record") || (name === "note" && a.action === "create"));
  if (locked && !newContent && !["web_lookup","weather","phone_script","message_announcements","audio_route","battery","device_api","help"].includes(name)) {
    return "Unlock the phone to use that device or personal-data action. While locked, you can ask for news, change the audio output, dictate a new note, or record a new memo with hands-free enabled.";
  }
  switch (name) {
    case "message_announcements": {
      if (!current()) return "Session ended.";
      if (a.action === "pause" && (!Number.isSafeInteger(a.minutes) || a.minutes < 1 || a.minutes > 2147483647)) return "Ask how many minutes to pause.";
      return Phone.messageAnnouncementControl(a.action, a.action === "pause" ? a.minutes : 0);
    }
    case "memory": return native("memory");
    case "device_api": return native("device_api");
    case "battery": return native("battery");
    case "group_ringtone": {
      await permission(P.PERMISSIONS.READ_CONTACTS);
      const plan = JSON.parse(await native("ringtone_group_prepare"));
      if (plan.members.length) {
        const detail = "Set " + plan.tone + " for " + plan.members.length + " named phone contacts." +
          (plan.protectedTone ? " Keep " + plan.protectedTone + " for " + plan.protectedCount + "." : "") +
          " Already assigned: " + plan.already + ". Skipped: " + plan.skipped + ". Keep the phone default.";
        if (!await review("Change contact ringtones?", detail) || !current() || Phone.isPhoneLocked()) return "Cancelled.";
        await permission(P.PERMISSIONS.WRITE_CONTACTS);
        if (!current() || Phone.isPhoneLocked()) return "Cancelled.";
      }
      return native("ringtone_group_apply", plan);
    }
    case "ringtones": {
      if (a.action==="list") return native("ringtone_list");
      if (a.action==="check") {
        await permission(P.PERMISSIONS.READ_CONTACTS);
        return native("ringtone_check");
      }
      if (a.action!=="assign") return "Unknown ringtone action.";
      await permission(P.PERMISSIONS.READ_CONTACTS);
      const plan=JSON.parse(await native("ringtone_prepare"));
      const names=plan.members.map((member:{name:string})=>member.name).join(", ");
      if (!await review("Set contact ringtones?",plan.tone+" for "+names+".") || !current() || Phone.isPhoneLocked()) return "Cancelled.";
      await permission(P.PERMISSIONS.WRITE_CONTACTS);
      return native("ringtone_apply",plan);
    }
    case "recent_calls": await permission(P.PERMISSIONS.READ_CALL_LOG); return native("recent_calls");
    case "read_app": return (await import("./apps")).readApp(a.app,a.action,handsFree,current);
    case "x_feed":
    case "x_mentions": {
      const response=await Phone.liveRequest("provider",JSON.stringify({...a,action:name==="x_feed"?"timeline":"mentions"}));
      if (!JSON.parse(response).usePhone) return response;
      if (name==="x_mentions") return "Use X on the unlocked phone. Open Notifications, then Mentions, and read those visible posts.";
      return (await import("./apps")).readApp("x","open_read",handsFree,current);
    }
    case "gmail":
      if (name==="gmail" && a.action==="edit_draft" &&
          !await review("Update Gmail draft?", [a.to,a.subject,a.body].filter(Boolean).join(". "),undefined,"draft edits")) return "Draft edit cancelled.";
      if (!current() || Phone.isPhoneLocked()) return "Session ended.";
      return Phone.liveRequest("provider",JSON.stringify({...a,action:"gmail_"+a.action}));
    case "weather": return Phone.liveRequest("lookup", JSON.stringify({kind:"weather",question:a.question,city:a.city,region:a.region,country_code:a.country_code,unit:a.unit}));
    case "past_conversations": return Phone.liveRequest("history", JSON.stringify({action:"recall",mode:a.mode,query:a.query,id:a.id,cursor:a.cursor??0,offset:a.offset??0,before:a.before,exclude:a.exclude}));
    case "web_lookup": return Phone.liveRequest("lookup", JSON.stringify({query:a.query}));
    case "phone_script": {
      const {runPhoneScript} = await import("./phoneScript");
      return runPhoneScript(a.code,current,(tool,args)=>runTool(tool,args,current,record,review,handsFree,timing,placeCall),timing);
    }
    case "phone_access": return (await import("./access")).capabilityReport(handsFree);
    case "audio_route":
      if (!current() || !["speaker","earpiece","status"].includes(a.action)) return "That audio route is unavailable.";
      return Phone.voiceAudioRoute(a.action);
    case "help": return lesson(a.topic,Phone.assistantName?.() ?? "Digi");
    case "home_files":
      if (a.action === "rename") {
        if (typeof a.path !== "string" || !a.path.trim() || typeof a.new_name !== "string" || !a.new_name.trim())
          return "Ask which Home item to rename and what its new name should be.";
        if (a.new_name.startsWith("."))
          return "Nothing was renamed. DigiEye Home does not allow names starting with a dot. Ask which name the caller intended before retrying.";
        if (a.new_name !== a.new_name.trim() || /[\/\\\x00-\x1f\x7f]/.test(a.new_name))
          return "Nothing was renamed. Ask for one name without a slash, control character or surrounding spaces.";
        if (!current() || Phone.isPhoneLocked()) return "Cancelled.";
        return native(name);
      }
      if (["delete","restore","replace_file"].includes(a.action)) {
        const paths:unknown[] = a.action === "delete" ? (a.paths ?? [a.path]) : [a.path];
        if (!Array.isArray(paths) || !paths.length || paths.length>32 ||
            paths.some(path => typeof path !== "string" || !path.trim()) ||
            (paths.length>1 && a.action!=="delete") || new Set(paths).size!==paths.length) return "Give distinct, exact Home paths for this operation.";
        const plan = a.action==="delete" ? "Move to Recently deleted, including folder contents: "+paths.join(", ")+". You can restore these items."
          : a.action==="replace_file" ? "Replace the contents of "+a.path+"." : "Restore "+a.path+" to its original location.";
        const scope = a.action==="delete" ? "Home deletions" : a.action==="restore" ? "Home restores" : "file replacements";
        if (!await review("Change DigiEye Home?",plan,plan,scope) || !current() || Phone.isPhoneLocked()) return "Cancelled.";
        const receipts:string[]=[];
        for (const path of paths) {
          if (!current() || Phone.isPhoneLocked()) {receipts.push("Stopped before "+path+".");break;}
          try {receipts.push(await native(name,{...a,path}));}
          catch (error) {receipts.push("Stopped at "+path+": "+(error instanceof Error ? error.message : "Could not complete the change."));break;}
        }
        return receipts.join(" ");
      }
      if (a.action === "move") {
        if (!a.path?.trim() || typeof a.destination_folder !== "string") return "Ask which item to move and which folder should receive it.";
        if (!current() || !await review("Move in DigiEye Home?", "Move " + a.path + " into " + (a.destination_folder || "DigiEye Home") + ".",undefined,"file moves")) return "Cancelled.";
      }
      if (!current() || Phone.isPhoneLocked()) return "Cancelled.";
      return native(name);
    case "settings":
      if (a.action === "open" && !handsFree) return "Enable hands-free across apps first to inspect Settings in this conversation.";
      return native("settings");
    case "screen": {
      if (!handsFree) return "Enable hands-free across apps in DigiEye to work on another app's screen.";
      if (!["read","focus","activate","scroll","type","back"].includes(a.action)) return "Screen action missing or unknown. Read the current screen, then choose a supported action.";
      const screen = async (op: string, args = a) => {
        if (!current()) throw Error("Session ended.");
        try { return await Phone.screenAction(op, JSON.stringify(args)); }
        catch (error) {
          if (op === "read" || !current() || Phone.isPhoneLocked() || !/screen changed|did not accept that action/i.test(String(error))) throw error;
          const fresh = await Phone.screenAction("read","{}");
          throw Error("The previous screen action was rejected. Choose a step from this current screen: " + fresh);
        }
      };
      if (a.action === "activate") {
        const description = await screen("describe",{...a,reviewMetadata:true});
        const item = description.startsWith("{") ? JSON.parse(description) : {label:description};
        const label:string = item.label;
        if (!label.trim()) return "That button has no accessible name. Ask the user how to proceed.";
        if ((!item.preview && a.needs_review !== false) || /\b(send|post|publish|share|delete|remove|pay|transfer|buy|purchase|order|submit|install|allow|grant|confirm|reset|subscribe|call|save changes|enviar|publicar|compartir|borrar|eliminar|pagar|comprar|transferir|instalar|permitir|conceder|restablecer|llamar|suscribirse|guardar cambios)\b/i.test(label)) {
          if (!await review("Activate this control?", label,undefined,item.soundPicker && /^(ok|save|guardar|aceptar)$/i.test(label) ? "sound picker changes" : undefined) || !current() || Phone.isPhoneLocked()) return "Cancelled.";
        }
      }
      return screen(a.action);
    }
    case "apps":
      if (a.action === "open" || a.action === "android_home") {
        if (!current()) return "Session ended.";
        if (!handsFree) await Phone.speakAndWait("Switching apps pauses DigiEye. Use TalkBack there. Return through Recent apps to talk again.", true);
      }
      return native(name);
    case "note": return notes(a as NoteCommand);
    case "contact":
      if (a.action === "add" && (a.number || a.email)) {
        const detail = [a.name, a.number, a.email].filter(Boolean).join(". ");
        const spoken = [a.name, a.number && spokenNumber(a.number), a.email].filter(Boolean).join(". ");
        if (!await review("Create contact?", detail, spoken,"contact edits") || !current()) return "Cancelled.";
        await permission(P.PERMISSIONS.READ_CONTACTS);
        await permission(P.PERMISSIONS.WRITE_CONTACTS);
        return native("create_contact", a);
      }
      if (a.action !== "add") await permission(P.PERMISSIONS.READ_CONTACTS);
      if (a.action === "update") {
        const edit = JSON.parse(await native("prepare_contact_change"));
        const describe = (before: string, after: string) => edit.name + ". Change " + a.field + " from " + before + " to " + after + ".";
        const spoken = a.field === "phone" ? describe(spokenNumber(edit.before), spokenNumber(edit.after)) : undefined;
        if (!await review("Update contact?", describe(edit.before, edit.after), spoken,"contact edits") || !current()) return "Cancelled.";
        await permission(P.PERMISSIONS.WRITE_CONTACTS);
        return native("apply_contact_change", edit);
      }
      return native(name);
    case "agenda": await permission(P.PERMISSIONS.READ_CALENDAR); return native(name);
    case "inbox": await permission(P.PERMISSIONS.READ_SMS); return native(name);
    case "whatsapp_notifications": return native(name);
    case "export_note": {
      await writes;
      const book = JSON.parse(await Phone.readNotes());
      const note = book.notes?.[book.selected];
      if (!note) return "Open a local note first.";
      if (!await review("Export to Google Docs?", "Create a copy of " + note.title + " in the connected account.") || !current()) return "Cancelled.";
      return JSON.parse(await Phone.liveRequest("provider", JSON.stringify({action:"export", title: note.title, text:note.paragraphs.join("\n\n")}))).result;
    }
    case "open_x": return native(name);
    case "communicate": {
      if (!["sms","whatsapp","call"].includes(a.channel)) return "Unknown channel.";
      if (a.channel === "sms" && (typeof a.message !== "string" || !a.message.trim())) {
        return "Ask for the text message body before presenting it for review.";
      }
      const contactName = /^[+0-9() .-]+$/.test(a.recipient) ? undefined : a.recipient;
      if (a.channel === "call") await permission(P.PERMISSIONS.CALL_PHONE);
      if (contactName) await permission(P.PERMISSIONS.READ_CONTACTS);
      const number = await native("resolve");
      if (!current()) return "Voice connection changed before approval. The action did not start.";
      const detail = (address: string) => [contactName, address, a.message].filter(Boolean).join(". ");
      if (!await review(a.channel === "call" ? "Place call?" : a.channel === "sms" ? "Send text message?" : "Open WhatsApp draft?", detail(number), [contactName, "Phone number. " + spokenNumber(number), a.message && "Message. " + a.message].filter(Boolean).join(". ")) || !current()) return "Cancelled.";
      if (a.channel === "sms") await permission(P.PERMISSIONS.SEND_SMS);
      if (a.channel === "call" && placeCall) {
        if (!current() || Phone.isPhoneLocked()) return "Call cancelled before dialing.";
        return placeCall({...a,number});
      }
      return native(name, { ...a, number });
    }
    case "memo":
      if (a.action === "list") return native("list_memos");
      if (a.action === "select") return native("select_memo");
      if (a.action === "offline_draft") return native("memo_offline_draft");
      if (a.action === "review" || a.action === "transcribe") return readMemo(a.id);
      if (a.action === "cloud_transcribe") return transcribe(current, review, true, a.id);
      if (a.action !== "record") return "Unknown recording action.";
      if (a.duration_seconds !== undefined && (!Number.isInteger(a.duration_seconds) || a.duration_seconds < 5 || a.duration_seconds > 3600)) return "Choose a recording time between five seconds and one hour.";
      if (!current()) return "Session ended.";
      return record(a.duration_seconds);
    case "coding":
      if (a.action !== "status" && !await review("Cloud coding " + a.action + "?", String(a.task ?? "Cancel the active turn."),a.action==="cancel" ? "Stop the active coding task in the cloud workspace." : "Send the requested coding task to the cloud workspace. Task preview: "+String(a.task ?? "").replace(/\s+/g," ").slice(0,160),a.action==="cancel" ? undefined : "cloud coding steps")) return "Cancelled.";
      if (!current()) return "Session ended.";
      return JSON.parse(await Phone.liveRequest("coding", JSON.stringify(a))).result;
    default: return "This action is unavailable.";
  }
}
