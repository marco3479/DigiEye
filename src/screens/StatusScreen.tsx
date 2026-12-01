import React, { useEffect, useState } from "react";
import { ScrollView, Text, View } from "react-native";
import {Action, Row} from "./voiceUI";
import {useTheme} from "./theme";
import AccessibilityCapture from "../../modules/accessibility-capture";

type Props = {
  onOpenSettings: () => void;
};

export default function StatusScreen({ onOpenSettings }: Props) {
  const {s} = useTheme();
  const [accessibilityEnabled, setAccessibilityEnabled] = useState(false);
  const [hasApiKey, setHasApiKey] = useState(false);
  const [hasOverlay, setHasOverlay] = useState(false);

  useEffect(() => {
    checkStatus();
    const interval = setInterval(checkStatus, 3000);
    return () => clearInterval(interval);
  }, []);

  async function checkStatus() {
    try {
      const enabled = await AccessibilityCapture.isServiceEnabled();
      setAccessibilityEnabled(enabled);
      const key = await AccessibilityCapture.getApiKey("openai");
      setHasApiKey(!!key);
      const overlay = await AccessibilityCapture.hasOverlayPermission();
      setHasOverlay(overlay);
    } catch {}
  }

  const allGood = accessibilityEnabled && hasApiKey;

  return <ScrollView contentContainerStyle={s.page}>
    <Text accessibilityRole="header" style={s.heading}>Original controls</Text>
    <Text style={s.body}>{allGood ? "Ready to talk." : "Complete setup to use the original voice system."}</Text>
    <View style={s.group}>
      <Row label="Accessibility service" icon="smartphone" description={accessibilityEnabled ? "Enabled" : "Open Android accessibility settings"}
        action={() => AccessibilityCapture.openAccessibilitySettings()}/>
      <View style={s.divider}/><Row label="API key" icon="key" description={hasApiKey ? "Configured" : "Set up your key"} action={onOpenSettings}/>
      <View style={s.divider}/><Row label="Floating button" icon="circle" description={hasOverlay ? "Enabled" : "Allow display over other apps"}
        action={() => AccessibilityCapture.requestOverlayPermission()}/>
    </View>
    {allGood && <Text style={s.body}>Press Volume Down three times quickly, then say “Describe the screen.”</Text>}
    <Action label="Open DigiEye settings" icon="settings" dark action={onOpenSettings}/>
  </ScrollView>;
}
