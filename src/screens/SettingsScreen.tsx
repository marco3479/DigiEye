import React, { useEffect, useState } from "react";
import {

  Text,
  View,
  Pressable,
  TextInput,
  Alert,
  ScrollView,

} from "react-native";
import {Action, Row} from "./voiceUI";
import {useTheme} from "./theme";
import AccessibilityCapture from "../../modules/accessibility-capture";

type Props = {
  onBack: () => void;
};

const AUDIO_LEVELS = [
  { value: "full", label: "Full", desc: "All sounds" },
  { value: "minimal", label: "Minimal", desc: "Important only" },
  { value: "off", label: "Off", desc: "Silent" },
] as const;

export default function SettingsScreen({ onBack }: Props) {
  const {s, color} = useTheme();
  const [apiKey, setApiKey] = useState("");
  const [hasKey, setHasKey] = useState(false);
  const [editing, setEditing] = useState(false);
  const [audioLevel, setAudioLevel] = useState("full");
  const [wakeWordEnabled, setWakeWordEnabled] = useState(false);

  useEffect(() => {
    loadSettings();
  }, []);

  async function loadSettings() {
    try {
      const key = await AccessibilityCapture.getApiKey("openai");
      if (key) {
        setHasKey(true);
        setApiKey("sk-...hidden");
      }
      const level = await AccessibilityCapture.getAudioCueLevel();
      setAudioLevel(level);
      const wake = await AccessibilityCapture.isWakeWordEnabled();
      setWakeWordEnabled(wake);
    } catch {}
  }

  function startEditing() {
    setEditing(true);
    setApiKey("");
  }

  async function saveKey() {
    if (!apiKey.trim() || apiKey === "sk-...hidden") {
      Alert.alert("Enter a Key", "Please enter a valid OpenAI API key.");
      return;
    }
    try {
      AccessibilityCapture.setApiKey("openai", apiKey.trim());
      setHasKey(true);
      setEditing(false);
      setApiKey("sk-...hidden");
      Alert.alert("Saved", "API key updated successfully.");
    } catch {
      Alert.alert("Error", "Failed to save API key.");
    }
  }

  function handleAudioLevel(level: string) {
    setAudioLevel(level);
    AccessibilityCapture.setAudioCueLevel(level as "full" | "minimal" | "off");
  }

  function handleWakeWord(enabled: boolean) {
    setWakeWordEnabled(enabled);
    AccessibilityCapture.setWakeWordEnabled(enabled);
  }

  return <ScrollView contentContainerStyle={s.page} keyboardShouldPersistTaps="handled">
    <Row label="Back to original controls" icon="arrow-left" action={onBack}/>
    <Text accessibilityRole="header" style={s.heading}>Original settings</Text>
    <Text accessibilityRole="header" style={s.sectionTitle}>API key</Text>
    {!editing && hasKey ? <Row label="Change API key" description="A key is configured on this phone." icon="key" action={startEditing}/> : <>
      <TextInput style={s.input} placeholder="API key" placeholderTextColor={color.quiet} value={apiKey === "sk-...hidden" ? "" : apiKey}
        onChangeText={setApiKey} autoCapitalize="none" autoCorrect={false} secureTextEntry accessibilityLabel="OpenAI API key"/>
      <Action label="Save API key" icon="check" dark action={saveKey}/>
    </>}
    <Text accessibilityRole="header" style={s.sectionTitle}>Audio cues</Text>
    <View style={s.group}>{AUDIO_LEVELS.map(level => <Row key={level.value} label={level.label} description={level.desc} icon="volume-2"
      selected={audioLevel === level.value} action={() => handleAudioLevel(level.value)}/>)}</View>
    <Text accessibilityRole="header" style={s.sectionTitle}>Activation</Text>
    <Pressable accessibilityRole="switch" accessibilityLabel="Original wake phrase" accessibilityState={{checked:wakeWordEnabled}}
      style={[s.group,s.row]} onPress={() => handleWakeWord(!wakeWordEnabled)}>
      <Text style={[s.rowTitle,s.grow]}>Original wake phrase</Text><Text style={s.toggle}>{wakeWordEnabled ? "On" : "Off"}</Text>
    </Pressable>
    <Text style={s.body}>You can also use three Volume Down presses or the floating button.</Text>
    <Row label="Open accessibility settings" icon="smartphone" action={() => AccessibilityCapture.openAccessibilitySettings()}/>
    <Text accessibilityRole="header" style={s.sectionTitle}>About</Text>
    <Text style={s.body}>Version 1.0.0</Text>
  </ScrollView>;
}
