import React, {useState} from "react";
import {Text, View} from "react-native";
import {lessons,lesson} from "../live/help";
import {Action, IconName, Row} from "./voiceUI";
import {useTheme} from "./theme";

const topics: {key:keyof typeof lessons; title:string; icon:IconName}[] = [
  {key:"controls",title:"Start and stop speaking",icon:"mic"},
  {key:"apps",title:"Get help in other apps",icon:"smartphone"},
  {key:"home",title:"Organize files and folders",icon:"folder"},
  {key:"writing",title:"Write and edit notes",icon:"edit-3"},
  {key:"communication",title:"Call or message someone",icon:"phone"},
  {key:"memos",title:"Record and transcribe",icon:"headphones"},
  {key:"connected",title:"Use connected services",icon:"link"},
];
export default function VoiceGuide({name,report, canSpeak}: {name:string;report:(message:string)=>void; canSpeak:boolean}) {
  const {s} = useTheme();
  const [topic,setTopic] = useState<keyof typeof lessons>("overview");
  return <>
    <Text accessibilityRole="header" style={s.heading}>How to use DigiEye</Text>
    <View style={s.context}><Text style={s.body}>{lessons.overview}</Text>
      <Action label="Read introduction aloud" icon="volume-2" disabled={!canSpeak} action={() => report(lessons.overview)}/></View>
    <Text accessibilityRole="header" style={s.sectionTitle}>Choose a topic</Text>
    <View style={s.group}>{topics.map(({key,title,icon},i) => <React.Fragment key={key}>
      {i > 0 && <View style={s.divider}/>}
      <Row label={title} icon={icon} selected={topic === key} action={() => { setTopic(key); if (canSpeak) report(lesson(key,name)); }}/>
      {topic === key && <Text selectable style={[s.body,{paddingHorizontal:16,paddingBottom:16}]}>{lesson(key,name)}</Text>}
    </React.Fragment>)}</View>
  </>;
}
