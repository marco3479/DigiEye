import React, { useEffect, useState } from "react";
import {
  ScrollView,
  Text,
  TextInput,
  Alert,
} from "react-native";
import {Action} from "./voiceUI";
import {useTheme} from "./theme";
import AccessibilityCapture from "../../modules/accessibility-capture";

type Props = {
  onComplete: () => void;
};

export default function SetupScreen({ onComplete }: Props) {
  const {s, color} = useTheme();
  const [step, setStep] = useState(0);
  const [accessibilityEnabled, setAccessibilityEnabled] = useState(false);
  const [apiKey, setApiKey] = useState("");
  const [saving, setSaving] = useState(false);

  useEffect(() => {
    checkAccessibility();
    const interval = setInterval(checkAccessibility, 2000);
    return () => clearInterval(interval);
  }, []);

  async function checkAccessibility() {
    try {
      const enabled = await AccessibilityCapture.isServiceEnabled();
      setAccessibilityEnabled(enabled);
      if (enabled && step === 0) setStep(1);
    } catch {}
  }

  async function saveApiKey() {
    if (!apiKey.trim()) {
      Alert.alert("API Key Required", "Please enter your OpenAI API key.");
      return;
    }
    setSaving(true);
    try {
      AccessibilityCapture.setApiKey("openai", apiKey.trim());
      setStep(2);
    } catch (e) {
      Alert.alert("Error", "Failed to save API key.");
    }
    setSaving(false);
  }

  return <ScrollView contentContainerStyle={s.page} keyboardShouldPersistTaps="handled">
    <Text accessibilityRole="header" style={s.heading}>Original setup</Text>
    <Text style={s.description}>Step {step + 1} of 3</Text>
    {step === 0 ? <>
      <Text accessibilityRole="header" style={s.sectionTitle}>Enable screen access</Text>
      <Text style={s.body}>Enable DigiEye in Android accessibility settings to operate controls in other apps.</Text>
      <Action label="Open accessibility settings" icon="smartphone" dark action={() => AccessibilityCapture.openAccessibilitySettings()}/>
      {accessibilityEnabled && <Action label="Continue" icon="arrow-right" action={() => setStep(1)}/>}
    </> : step === 1 ? <>
      <Text accessibilityRole="header" style={s.sectionTitle}>OpenAI API key</Text>
      <Text style={s.body}>The original voice system uses a key stored on this phone.</Text>
      <TextInput style={s.input} accessibilityLabel="OpenAI API key input" placeholder="API key" placeholderTextColor={color.quiet}
        value={apiKey} onChangeText={setApiKey} autoCapitalize="none" autoCorrect={false} secureTextEntry/>
      <Action label={saving ? "Saving…" : "Save and continue"} icon="check" dark disabled={saving} action={saveApiKey}/>
    </> : <>
      <Text accessibilityRole="header" style={s.sectionTitle}>Ready to talk</Text>
      <Text style={s.body}>Press Volume Down three times quickly. Try “Describe the screen.” Say “That’s all” to finish.</Text>
      <Action label="Start using DigiEye" icon="mic" dark action={onComplete}/>
    </>}
  </ScrollView>;
}
