import React, { useEffect, useState } from "react";
import { BackHandler, PermissionsAndroid, Platform } from "react-native";
import { SafeAreaProvider, SafeAreaView } from "react-native-safe-area-context";
import { StatusBar } from "expo-status-bar";
import AccessibilityCapture from "../modules/accessibility-capture";
import SetupScreen from "./screens/SetupScreen";
import StatusScreen from "./screens/StatusScreen";
import SettingsScreen from "./screens/SettingsScreen";
import {ThemeProvider, useTheme} from "./screens/theme";
import {Row} from "./screens/voiceUI";
import LiveScreen from "./screens/LiveScreen";

type Screen = "setup" | "status" | "settings";

export default function App() {
  return <SafeAreaProvider><ThemeProvider><AppContent /></ThemeProvider></SafeAreaProvider>;
}

function AppContent() {
  const {s} = useTheme();
  const [legacy, setLegacy] = useState(false);
  useEffect(() => {
    if (!legacy) return;
    const back = BackHandler.addEventListener("hardwareBackPress", () => { setLegacy(false); return true; });
    return () => back.remove();
  }, [legacy]);
  if (!legacy) return <LiveScreen legacy={() => setLegacy(true)} />;
  return <SafeAreaView style={s.fill}><Row label="Return to DigiEye Live" icon="arrow-left" action={() => setLegacy(false)}/><LegacyApp /></SafeAreaView>;
}

function LegacyApp() {
  const {isDark} = useTheme();
  const [screen, setScreen] = useState<Screen>("setup");
  const [checkingSetup, setCheckingSetup] = useState(true);

  useEffect(() => {
    checkIfSetupComplete();
  }, []);

  async function checkIfSetupComplete() {
    try {
      // Request runtime permissions for voice input and file access
      if (Platform.OS === "android") {
        const permissions: string[] = [
          PermissionsAndroid.PERMISSIONS.RECORD_AUDIO,
        ];
        if (Number(Platform.Version) >= 33) {
          permissions.push(
            PermissionsAndroid.PERMISSIONS.READ_MEDIA_IMAGES,
            PermissionsAndroid.PERMISSIONS.READ_MEDIA_VIDEO,
            PermissionsAndroid.PERMISSIONS.READ_MEDIA_AUDIO
          );
        } else {
          permissions.push(
            PermissionsAndroid.PERMISSIONS.READ_EXTERNAL_STORAGE
          );
        }
        await PermissionsAndroid.requestMultiple(permissions as any);
      }

      const enabled = await AccessibilityCapture.isServiceEnabled();
      const key = await AccessibilityCapture.getApiKey("openai");
      if (enabled || key) {
        // Go to status screen if either service is on or key is set.
        // Status screen shows what still needs attention.
        setScreen("status");
      }
    } catch {}
    setCheckingSetup(false);
  }

  if (checkingSetup) return null;

  return (
    <>
      <StatusBar style={isDark ? "light" : "dark"} />
      {screen === "setup" && (
        <SetupScreen onComplete={() => setScreen("status")} />
      )}
      {screen === "status" && (
        <StatusScreen onOpenSettings={() => setScreen("settings")} />
      )}
      {screen === "settings" && (
        <SettingsScreen onBack={() => setScreen("status")} />
      )}
    </>
  );
}
