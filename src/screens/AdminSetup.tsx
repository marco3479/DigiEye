import React, {useEffect,useState} from "react";
import {AppState, Linking, Pressable, PermissionsAndroid, Text, TextInput, View} from "react-native";
import {accessGroups, appConnections, phoneAccess} from "../live/access";
import Phone from "../../modules/accessibility-capture";
import {Action, Icon, Row, Wave} from "./voiceUI";
import {useTheme} from "./theme";

type Checks = {paired:boolean; mic:boolean; screen:boolean; notifications:boolean; alerts:boolean; pauseUntil:number; permissions:Record<string,string>};
export default function AdminSetup({name,saveName,handsFree, toggleWake, busy, guide, openConversation, openCompanion, report}:{
  name:string; saveName:(value:string)=>Promise<string>;
  handsFree:"off"|"starting"|"on"; toggleWake:()=>void; busy:boolean;
  guide:()=>void; openConversation:()=>void; openCompanion:()=>void; report:(text:string)=>void;
}) {
  const {s, color, mode, choose} = useTheme();
  const [showAppearance,setShowAppearance] = useState(false);
  const [apps,setApps] = useState<Awaited<ReturnType<typeof appConnections>>>();
  const [checks,setChecks] = useState<Checks>();
  const [checkFailed,setCheckFailed] = useState(false);
  const [widget,setWidget] = useState(() => Phone.voiceWidgetEnabled());
  const [batch,setBatch] = useState(() => Phone.batchReviews());
  const [callerNames,setCallerNames] = useState(() => Phone.callerVoiceNames?.() ?? false);
  const [autoTranscribe,setAutoTranscribe] = useState(() => Phone.autoTranscribe?.() ?? true);
  const [editingName,setEditingName]=useState<string|null>(null);
  const [nameError,setNameError]=useState("");
  const [pairHelp,setPairHelp] = useState(false);
  const [connection,setConnection] = useState("");
  const [errors,setErrors] = useState<{id:number;at:number;session:string;detail:string}[]|null>(null);
  const [errorPageFailed,setErrorPageFailed] = useState(false);
  async function readErrors(before=0) {
    try { const page=JSON.parse(await Phone.readErrorDetails(before)); setErrors(page); setErrorPageFailed(false); }
    catch { setErrorPageFailed(true); }
  }
  const [revision,setRevision] = useState(0);
  useEffect(() => {
    let mounted = true;
    let version = 0;
    const refresh = async () => {
      const request = ++version;
      try {
        void appConnections().then(value=>{if (mounted && request === version) setApps(value);}).catch(()=>{if (mounted && request===version) setApps(undefined);});
        Phone.refreshCallControls();
        const [paired,mic,screen,permissions] = await Promise.all([Phone.livePaired(),PermissionsAndroid.check(PermissionsAndroid.PERMISSIONS.RECORD_AUDIO),Phone.isServiceEnabled(),phoneAccess()]);
        if (mounted && request === version) {setChecks({paired,mic,screen,permissions,notifications:Phone.notificationAccess(),alerts:Phone.messageAlerts(),pauseUntil:Phone.messageAlertsPausedUntil()}); setCheckFailed(false);}
      } catch {if (mounted && request === version) {setChecks(undefined); setCheckFailed(true);}}
    };
    void refresh();
    const listener = AppState.addEventListener("change", state => {if (state === "active") void refresh();});
    return () => {mounted=false; listener.remove();};
  }, [revision,handsFree]);
  useEffect(() => {
    if (!checks?.pauseUntil) return;
    const timer = setTimeout(() => setRevision(v=>v+1), Math.min(2147483647, Math.max(0, checks.pauseUntil-Date.now())));
    return () => clearTimeout(timer);
  }, [checks?.pauseUntil,revision]);
  const unknown = checkFailed ? "Status unavailable" : "Checking…";
  const ready = handsFree === "on";
  const title = ready ? `Hey ${name} is on` : handsFree === "starting" ? "Starting hands-free" : "Hands-free is off";
  const detail = ready ? `Say “Hey ${name}”. You can start talking during the greeting.` :
    "Enable the wake phrase so the phone user can ask for help from another app.";
  return <>
    <Text accessibilityRole="header" style={s.heading}>Phone setup</Text>
    <View style={s.hero}>
      <Text style={s.heroLabel}>Voice activation</Text>
      <Text accessibilityRole="header" style={s.heroTitle}>{title}</Text>
      <Text style={[s.body,{color:color.heroDetail}]}>{detail}</Text>
      <Wave/>
      <Action label={ready ? "Turn off hands-free" : `Enable Hey ${name} across apps`} icon={ready ? "power" : "radio"}
        disabled={handsFree === "starting" || (!ready && busy)} action={toggleWake}/>
    </View>
    <View style={s.group}><Row label="Admin companion" icon="monitor" description="Pair a browser and choose which conversations to share." action={openCompanion}/></View>
    <View style={s.stack}><Text accessibilityRole="header" style={s.sectionTitle}>Phone tasks</Text>
      <View style={s.group}>{accessGroups.map(group=><Row key={group.label} label={group.label} icon="key"
        description={group.detail+" · "+(checks?.permissions[group.label] ?? unknown)}
        action={async()=>{
          try {
            const missing: Parameters<typeof PermissionsAndroid.request>[0][] = [];
            for (const permission of group.permissions) if (!await PermissionsAndroid.check(permission)) missing.push(permission);
            if (!missing.length) {report(group.label+" access allowed.");return;}
            const result=await PermissionsAndroid.requestMultiple(missing);
            if (Object.values(result).includes(PermissionsAndroid.RESULTS.NEVER_ASK_AGAIN)) await Linking.openSettings();
          } catch {report("Could not update "+group.label+" access.");}
          finally {setRevision(n=>n+1);}
        }}/>)}</View></View>
    <View style={s.stack}>
      <Text accessibilityRole="header" style={s.sectionTitle}>Device setup</Text>
      <View style={s.group}>
        <Row label="Assistant name" icon="mic" description={name} action={()=>{setEditingName(name);setNameError("");}}/>
        {editingName!==null && <View style={s.context}>
          <TextInput accessibilityLabel="Assistant name" value={editingName} maxLength={24} autoCapitalize="words"
            onChangeText={setEditingName} style={s.input}/>
          <Action label="Save assistant name" icon="check" action={async()=>{
            try {await saveName(editingName);setEditingName(null);}
            catch(error){setNameError(String(error).includes("recognize") ? "Choose a name the offline listener recognizes." : "Use one name of 2 to 24 letters and check the internet connection.");}
          }}/>
          {!!nameError && <Text accessibilityLiveRegion="polite" style={s.body}>{nameError}</Text>}
        </View>}
        <View style={s.divider}/><Row label="Appearance" description={mode === "System" ? "Use phone setting" : mode}
          icon="sun" action={() => setShowAppearance(!showAppearance)}/>
        {showAppearance && <View style={s.context} accessibilityRole="radiogroup" accessibilityLabel="Appearance">
          {(["System","Light","Dark"] as const).map(option => <Pressable key={option} accessibilityRole="radio"
            accessibilityLabel={option} accessibilityState={{checked: mode === option}} onPress={() => choose(option)}
            style={({pressed}) => [s.row, pressed && s.pressed]}>
            <Icon name={mode === option ? "check-circle" : "circle"} />
            <Text style={s.rowTitle}>{option}</Text>
          </Pressable>)}
        </View>}
        <View style={s.divider}/><Row label="Error log" icon="activity" description="Recent errors saved on this phone"
          action={()=>{if(errors===null) void readErrors(); else {setErrors(null);setErrorPageFailed(false);}}}/>
        {errorPageFailed && <Text style={s.body}>Couldn’t read the phone’s error log.</Text>}
        {errors!==null && <View style={s.context}>
          {!errors.length && <Text style={s.body}>No errors on this page.</Text>}
          {errors.map(row=><Text key={row.id} selectable style={s.body}>{new Date(row.at).toLocaleString()}  {row.session}{"\n"}{row.detail}</Text>)}
          {errors.length===25 && <Action label="Older errors" icon="chevron-down" action={()=>void readErrors(errors[errors.length-1].id)}/>}
          <Action label="Latest errors" icon="refresh-cw" action={()=>void readErrors()}/>
        </View>}
        <View style={s.divider}/><Row label="Device pairing" icon="link" description={!checks ? unknown : checks.paired ? "Phone paired" : "Set up this phone"}
          action={() => setPairHelp(!pairHelp)}/>
        {pairHelp && <View style={[s.context,{margin:10}]}>
          <Text style={s.body}>{Phone.isPlayEdition() ? "To copy your setup, open the original DigiEye app on this phone and choose Transfer to Play edition." : "The cloud build uses Wi-Fi or mobile data. After installing the private Play release, copy this phone’s setup to it here."}</Text>
          {!Phone.isPlayEdition() && <Row label="Transfer to Play edition" icon="smartphone" action={async()=>{
            try {await Phone.transferToPlay();} catch(error){report(error instanceof Error ? error.message : "Could not start transfer.");}
          }}/>}
          <Row label="Test voice connection" icon="refresh-cw" action={async () => {
            setConnection("Checking connection…");
            try {
              const result = JSON.parse(await Phone.liveRequest("status",JSON.stringify({action:"assistant_name"})));
              setConnection(result.service === "digieye-cloud" ? "Connected to DigiEye on Vercel." : "Connected to the DigiEye server.");
            } catch {
              setConnection("Could not reach the voice server. Check the phone’s internet connection.");
            }
            setRevision(n=>n+1);
          }}/>
          {!!connection && <Text accessibilityLiveRegion="polite" style={s.body}>{connection}</Text>}
        </View>}
        <View style={s.divider}/><Row label="Microphone access" icon="mic" accent={color.blush}
          description={!checks ? unknown : checks.mic ? "Allowed" : "Permission needed for voice"}
          action={async () => {try {const permission = PermissionsAndroid.PERMISSIONS.RECORD_AUDIO;
            if (await PermissionsAndroid.check(permission)) {report("Microphone access allowed."); return;}
            const result = await PermissionsAndroid.request(permission);
            if (result === PermissionsAndroid.RESULTS.NEVER_ASK_AGAIN) await Linking.openSettings();
            else report(result === PermissionsAndroid.RESULTS.GRANTED ? "Microphone access allowed." : "Microphone permission was declined.");}
            catch {report("Could not check microphone access.");} finally {setRevision(n=>n+1);}}}/>
        <View style={s.divider}/><Row label="Phone accessibility settings" icon="smartphone" accent={color.green}
          description={!checks ? unknown : checks.screen ? "Screen assistance enabled" : "Enable DigiEye to use controls in other apps"}
          action={Phone.openAccessibilitySettings}/>
        <View style={s.divider}/><Row label="Floating voice controls" icon="mic"
          description={widget ? "On · Drag the DigiEye logo to move the controls. Tap it to fold or expand them." : "Off · Show Talk and microphone controls over other apps"}
          action={() => {Phone.setVoiceWidgetEnabled(!widget); setWidget(!widget); if (!widget && checks?.screen === false) Phone.openAccessibilitySettings();}}/>
        <View style={s.divider}/><Row label="Accessibility shortcut" icon="mic"
          description="In Android Accessibility, select DigiEye and enable its shortcut. Choose the accessibility button. With hands-free on, its controls work over your current app."
          action={Phone.openAccessibilitySettings}/>
        <View style={s.divider}/><Row label="Group similar approvals" icon="layers"
          description={batch ? "Offer one approval per type of change for this conversation" : "Ask for each reviewed action"}
          action={() => {Phone.setBatchReviews(!batch);setBatch(!batch);}}/>
        <View style={s.divider}/><Row label="Bilingual memo transcription" icon="file-text"
          description={autoTranscribe ? "On · Each new saved memo is sent to OpenAI for an English and Spanish transcript" : "Off · Memos stay on the phone until you request cloud transcription"}
          action={() => {Phone.setAutoTranscribe(!autoTranscribe); setAutoTranscribe(!autoTranscribe);}}/>
        <View style={s.divider}/><Row label="Speak caller names with Digi’s voice" icon="phone"
          description={callerNames ? "On · Sends the caller name to OpenAI for this announcement" : "Off · Calls use a private, on-device greeting. Enable to send the caller name to OpenAI to read it aloud."}
          action={() => {Phone.setCallerVoiceNames(!callerNames); setCallerNames(!callerNames);}}/>
        <View style={s.divider}/><Row label="Notification access" icon="smartphone"
          description={checks?.notifications ? "WhatsApp previews available" : "Allow DigiEye to read incoming message previews"}
          action={() => {void Linking.sendIntent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS").catch(() => report("Open Settings and search for Notification access."));}}/>
        <View style={s.divider}/><Row label="Announce new messages" icon="volume-2"
          description={checks?.pauseUntil ? "Paused until "+new Date(checks.pauseUntil).toLocaleString()+ " · Tap to resume" : checks?.alerts ? "On · names and message contents stay private" : `Off · announce SMS and WhatsApp while waiting for Hey ${name}`}
          action={() => {Phone.setMessageAlerts(Boolean(Phone.messageAlertsPausedUntil()) || !Phone.messageAlerts()); setRevision(v=>v+1);}}/>
      </View>
    </View>
    <View style={s.stack}><Text accessibilityRole="header" style={s.sectionTitle}>Communication apps</Text>
      {apps ? Object.entries({...apps.installed,google:true}).filter(([,installed])=>installed).map(([name])=>{
        const labels:Record<string,string>={google:"Google Docs",gmail:"Gmail",whatsapp:"WhatsApp",facebook:"Facebook",messenger:"Messenger",instagram:"Instagram",x:"X"};
        const account = name==="x" || name==="gmail" || name==="google" ? apps.accounts[name] : undefined;
        if (account && ["Account linked","Reconnect account","Account sign-in needed"].includes(account)) {
          const linked=account==="Account linked";
          return <Row key={name} label={(linked || account==="Reconnect account" ? "Reconnect " : "Connect ")+labels[name]}
            description={account} icon="link" action={async()=>{
              try {
                const response=JSON.parse(await Phone.liveRequest("connect",JSON.stringify({service:name})));
                await Linking.openURL(response.url);
              } catch {report("Could not open "+labels[name]+" sign-in. Check the account connection and try again.");}
            }}/>;
        }
        return <Text key={name} style={s.body}>{labels[name]} · {checks?.screen ? "Screen access enabled" : "Screen access needed"} · {apps.notificationAccess ? "Previews enabled" : "Previews off"}{account ? " · "+account : ""}</Text>;
      }) : <Text style={s.body}>App connection status unavailable</Text>}
    </View>
    <View style={s.stack}><Text accessibilityRole="header" style={s.sectionTitle}>Conversations</Text>
      <Text style={s.body}>Read saved transcripts and pair your admin browser in Tools → Conversations.</Text>
      <View style={s.group}><Row label="Open conversation" icon="headphones" action={openConversation}/>
        <View style={s.divider}/><Row label="Try a spoken lesson" icon="book-open" action={guide}/></View>
    </View>
  </>;
}
