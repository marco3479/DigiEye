import React, {useEffect, useState} from "react";
import {Pressable, Text, View} from "react-native";
import {readMemo} from "../live/actions";
import Phone from "../../modules/accessibility-capture";
import {Action, Icon, Row} from "./voiceUI";
import {useTheme} from "./theme";

export type Shelf = "Files" | "Notes" | "Recordings";
type Item = {name: string; folder?: boolean; id?: string; paragraphs?: string[]};
type Props = {
  shelf: Shelf; changeShelf: (shelf: Shelf) => void; report: (text: string) => void;
  announce: (text:string) => void; recording: boolean; active: boolean; play: (id: string) => void; stopPlayback: () => void; record: () => void; transcribe: () => void; readCurrent: () => void;
};
export default function PhoneLibrary({shelf, changeShelf, report, announce, recording, active, play, stopPlayback, record, transcribe, readCurrent}: Props) {
  const {s, color} = useTheme();
  const [path, setPath] = useState("");
  const [items, setItems] = useState<Item[]>([]);
  const [message, setMessage] = useState("Loading…");
  const [content, setContent] = useState("");
  const [selected, setSelected] = useState("");
  useEffect(() => {
    let current = true;
    setItems([]); setMessage("Loading…"); setContent(""); setSelected("");
    async function read() {
      let rows: Item[];
      if (shelf === "Files") rows = JSON.parse(await Phone.phoneAction("home_files", JSON.stringify({action:"browse", path})));
      else if (shelf === "Notes") {
        const book = JSON.parse(await Phone.readNotes());
        rows = (book.notes ?? []).map((n: {title:string; paragraphs:string[]}) => ({name:n.title, paragraphs:n.paragraphs}));
      } else {
        const memos: {id:string; recorded:string}[] = JSON.parse(await Phone.phoneAction("list_memos", "{}"));
        rows = memos.map(m => ({name:m.recorded,id:m.id}));
        if (rows.length) {
          const memo = JSON.parse(await Phone.phoneAction("selected_memo", "{}"));
          if (current) setSelected(memo.id);
        }
      }
      if (current) {setItems(rows); setMessage(rows.length ? "" : shelf === "Files" ? "This folder is empty." : shelf === "Notes" ? "No saved notes yet." : "No saved recordings yet.");}
    }
    read().catch(() => {if (current) setMessage("Could not load " + shelf.toLowerCase() + ". Open this section again to retry.");});
    return () => {current = false;};
  }, [shelf, path, recording]);

  async function open(item: Item) {
    if (shelf === "Files") {
      const next = path ? path + "/" + item.name : item.name;
      if (item.folder) {setPath(next); announce("Opened folder " + item.name + "."); return;}
      const text = await Phone.phoneAction("home_files", JSON.stringify({action:"read",path:next}));
      setContent(text); announce(text);
    } else if (shelf === "Notes") {
      const text = item.name + ". " + (item.paragraphs?.join("\n\n") || "This note is empty.");
      setContent(text); announce(text);
    } else {
      await Phone.phoneAction("select_memo", JSON.stringify({id:item.id}));
      setContent(await readMemo(item.id));
      setSelected(item.id ?? ""); report("Selected recording from " + item.name + ".");
    }
  }
  return <>
    <Text accessibilityRole="header" style={s.heading}>Library</Text>
    <View style={{flexDirection:"row", flexWrap:"wrap",gap:5}}>
      {(["Files","Notes","Recordings"] as const).map(name => <Pressable key={name} accessibilityRole="tab"
        accessibilityState={{selected:name === shelf}} onPress={() => changeShelf(name)}
        style={[{minHeight:48, paddingHorizontal:13,justifyContent:"center",borderRadius:15}, {backgroundColor: name === shelf ? color.plum : color.lilac}]}>
        <Text style={[s.rowTitle, {color:name === shelf ? color.onPlum : color.ink}]}>{name}</Text></Pressable>)}
    </View>
    {shelf === "Recordings" && <View style={s.stack}>
      <Action label={recording ? "Stop and save recording" : "Record a memo"} icon={recording ? "square" : "mic"} action={record}/>
      <Row label="Play selected recording" icon="volume-2" disabled={active || recording || !selected} action={() => play(selected)}/>
      <Row label="Stop playback" icon="square" action={stopPlayback}/>
      <Row label="Request cloud transcription" icon="file-text" disabled={active || recording || !selected} action={transcribe}/>
    </View>}
    {shelf === "Notes" && <Row label="Read current note" icon="volume-2" action={readCurrent}/>}
    {shelf === "Files" && !!path && <Row label="Up one folder" icon="arrow-up-left" action={() => {setPath(path.split("/").slice(0,-1).join("/")); announce("Opened parent folder.");}}/>}
    <Text accessibilityRole="header" style={s.sectionTitle}>{shelf === "Files" ? (path || "DigiEye Home") : "Saved " + shelf.toLowerCase()}</Text>
    {!!message && <Text style={s.body}>{message}</Text>}
    {items.length > 0 && <View style={s.group}>{items.map((item,i) => <React.Fragment key={item.id ?? item.name}>
      {i > 0 && <View style={s.divider}/>}
      <Row label={item.name} hint={item.folder ? "Open folder" : shelf === "Recordings" ? "Show saved transcript" : "Read aloud"}
        icon={shelf === "Recordings" ? "headphones" : item.folder ? "folder" : "file-text"}
        selected={item.id ? item.id === selected : undefined} action={() => {void open(item).catch(() => report("Could not open that item."));}}/>
    </React.Fragment>)}</View>}
    {!!content && <View style={s.context}><Icon name="book-open"/><Text selectable style={s.body}>{content}</Text></View>}
  </>;
}
