import React,{useCallback,useEffect,useState} from "react";
import {AppState,Linking,Text,View} from "react-native";
import {Conversation,historyRequest} from "../live/history";
import {Row} from "./voiceUI";
import {useTheme} from "./theme";

export default function ConversationHistory() {
  const {s} = useTheme();
  const [sessions,setSessions] = useState<Conversation[]>([]);
  const [paired,setPaired] = useState(false);
  const [origin,setOrigin] = useState("");
  const [selected,select] = useState("");
  const [ticket,setTicket] = useState("");
  const [error,setError] = useState("");
  const [loaded,setLoaded] = useState(false);
  const [revision,refresh] = useState(0);
  useEffect(() => {
    let mounted = true, loading = false;
    const read = async () => {
      if (loading || AppState.currentState !== "active") return;
      loading = true;
      try {
        const data = await historyRequest("list");
        if (mounted) {setSessions(data.sessions); setPaired(data.paired); if (data.paired) setTicket(previous=>previous.startsWith("Mac: ") ? previous : ""); setOrigin(data.origin); setError(""); setLoaded(true); }
      } catch {if (mounted) setError("History is unavailable. Check your connection to the DigiEye server.");}
      finally {loading = false;}
    };
    void read();
    const timer=setInterval(read,3000);
    return () => {mounted=false; clearInterval(timer);};
  },[revision]);
  const pairing = useCallback(async (includeArchive = false) => {
    try {
      if (paired) {await historyRequest("revoke");setTicket("");}
      else {const data=await historyRequest("pair",{includeArchive});setTicket(data.code);}
      refresh(v=>v+1);
    } catch {setError("Could not change pairing. Check the connection and try again.");}
  },[paired]);
  const session = sessions.find(s=>s.id===selected);
  return <View style={s.stack}>
    <Text accessibilityRole="header" style={s.heading}>Conversations</Text>
    {error ? <Text accessibilityRole="alert" style={s.body}>{error}</Text> : null}
    {session ? <>
      <Row label="All conversations" icon="arrow-left" action={()=>select("")}/>
      <Text style={s.sectionTitle}>{new Date(session.started).toLocaleString()}</Text>
      {session.lines.map((line,i)=><View key={i} style={s.detailBox}><Text style={s.rowTitle}>{line.role}</Text><Text selectable style={s.body}>{line.role==="Phone" && line.text.startsWith("Web sources (") ? line.text.trim().split(/(https?:\/\/[^\s]+)/).map((part,n)=>/^https?:\/\//.test(part)
        ? <Text key={n} accessibilityRole="link" style={{textDecorationLine:"underline"}} onPress={()=>void Linking.openURL(part).catch(()=>setError("Could not open this source."))}>{part}</Text> : part) : line.text.trim()}</Text></View>)}
    </> : <>
      <Text style={s.body}>{paired ? "Your admin browser is paired." : "Choose which conversations to share. Enter the five-minute code in the admin browser."}</Text>
      {origin ? <View style={s.group}>
        <Row label={paired ? "Stop sharing and disconnect browser" : "Pair for new conversations"} icon="link" action={()=>pairing()}/>
        {!paired && <Row label="Pair and share saved conversations too" icon="archive" action={()=>pairing(true)}/>}
        {(ticket || paired) ? <Row label="Open admin companion" icon="monitor" description={origin} action={()=>{void Linking.openURL(origin).catch(()=>setError("Could not open the companion in your browser."));}}/> : null}
        {paired && origin.startsWith("https://") && !origin.endsWith(".vercel.app") && <Row label="Connect the Mac browser" icon="monitor" action={async()=>{
          try {const data=await historyRequest("mac_pair");setTicket("Mac: "+data.code);}
          catch {setError("Could not create a Mac pairing code.");}
        }}/>}
        {ticket ? <View style={s.context}><Text selectable style={s.body}>Open {ticket.startsWith("Mac: ") ? "http://127.0.0.1:8744 on the Mac" : origin} and enter {ticket.replace(/^Mac: /,"")}. The code expires in five minutes.</Text></View>:null}</View> : loaded ? <Text style={s.body}>The admin companion is offline for this phone. Its conversation history is available below.</Text> : null}
      {!sessions.length && loaded ? <Text style={s.body}>Your next conversation will appear here as you speak.</Text>:null}
      {sessions.map(session=><Row key={session.id} label={new Date(session.started).toLocaleString()} description={session.lines.find(l=>l.role==="You")?.text.trim().slice(0,90) || "Voice conversation"} icon="message-circle" action={()=>select(session.id)}/>)}
    </>}
  </View>;
}
