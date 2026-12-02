import {PermissionsAndroid as P} from "react-native";
import Phone from "../../modules/accessibility-capture";

export const accessGroups = [
  {label:"Calling", detail:"Find a saved contact and call them after a spoken confirmation", permissions:[P.PERMISSIONS.READ_CONTACTS,P.PERMISSIONS.CALL_PHONE]},
  {label:"Contacts", detail:"Look up, add and update contacts", permissions:[P.PERMISSIONS.READ_CONTACTS,P.PERMISSIONS.WRITE_CONTACTS]},
  {label:"Incoming calls", detail:"Say “answer,” “pick it up,” or “decline” while ringing. WhatsApp needs notification access.", permissions:[P.PERMISSIONS.READ_PHONE_STATE,P.PERMISSIONS.ANSWER_PHONE_CALLS]},
  {label:"Caller identification", detail:"Identify callers by number when Android provides it", permissions:[P.PERMISSIONS.READ_CALL_LOG]},
  {label:"Text messages", detail:"Read recent SMS and send a reviewed message", permissions:[P.PERMISSIONS.READ_SMS,P.PERMISSIONS.SEND_SMS]},
  {label:"Calendar", detail:"Read today’s agenda",permissions:[P.PERMISSIONS.READ_CALENDAR]},
];
export async function phoneAccess() {
  const entries = await Promise.all(accessGroups.map(async group => {
    const granted = await Promise.all(group.permissions.map(permission=>P.check(permission)));
    return [group.label,granted.every(Boolean) ? "Allowed" : granted.some(Boolean) ? "Partially allowed" : "Permission needed"];
  }));
  return Object.fromEntries(entries) as Record<string,string>;
}
export async function appConnections() {
  const [installed,accounts] = await Promise.all([
    Phone.phoneAction("installed_social","{}").then(text => JSON.parse(text) as Record<string,boolean>),
    Phone.liveRequest("provider",JSON.stringify({action:"status"})).then(text=>JSON.parse(text) as Record<string,string>)
      .catch(()=>({gmail:"Backend unavailable",x:"Backend unavailable",google:"Backend unavailable"})),
  ]);
  return {installed,accounts,notificationAccess:Phone.notificationAccess()};
}
export async function capabilityReport(handsFree:boolean) {
  const [screen, permissions, apps] = await Promise.all([Phone.isServiceEnabled(),phoneAccess(),appConnections()]);
  return JSON.stringify({screenAssistance:screen, handsFreeAcrossApps:handsFree,apps,permissions,conversationAudio:Phone.voiceAudioRoute("status")});
}
