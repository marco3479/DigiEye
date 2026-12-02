import {
  ConfigPlugin,
  withAndroidManifest,
  withMainApplication,
  withStringsXml,
  AndroidConfig,
} from "expo/config-plugins";
import { mkdirSync, writeFileSync } from "fs";
import { join } from "path";

const withDigiEyeConfig: ConfigPlugin = (config) => {
  config = withAccessibilityService(config);
  config = withScreenCaptureService(config);
  config = withAccessibilityStrings(config);
  config = withMainApplication(config, mod => {
    // LibWebRTC defaults Android emulators to 8 kHz even when their audio HAL supports 48 kHz.
    const marker = "WebRTCModuleOptions.getInstance().audioDeviceModule";
    if (mod.modResults.contents.includes(marker)) return mod;
    const anchor = "    loadReactNative(this)";
    if (!mod.modResults.contents.includes(anchor)) throw Error("Could not locate the Android voice initialization point.");
    mod.modResults.contents = mod.modResults.contents.replace(anchor, anchor + `
    if (BuildConfig.DEBUG && android.os.Build.HARDWARE in setOf("ranchu", "goldfish")) {
      com.oney.WebRTCModule.WebRTCModuleOptions.getInstance().audioDeviceModule =
        org.webrtc.audio.JavaAudioDeviceModule.builder(this)
          .setSampleRate(48000).setEnableVolumeLogger(false).createAudioDeviceModule()
    }`);
    return mod;
  });
  return config;
};

const withAccessibilityService: ConfigPlugin = (config) => {
  return withAndroidManifest(config, (mod) => {
    const mainApp = mod.modResults.manifest.application?.[0];
    if (!mainApp) return mod;

    // Add INTERNET permission (others are added by Expo automatically)
    const permissions = mod.modResults.manifest["uses-permission"] ?? [];
    const needed = [
      "android.permission.INTERNET",
      "android.permission.FOREGROUND_SERVICE",
      "android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION",
      "android.permission.FOREGROUND_SERVICE_SPECIAL_USE",
      "android.permission.WAKE_LOCK",
      "android.permission.CAPTURE_VIDEO_OUTPUT",
      "android.permission.SYSTEM_ALERT_WINDOW",
      "android.permission.RECORD_AUDIO",
      "android.permission.READ_MEDIA_IMAGES",
      "android.permission.READ_MEDIA_VIDEO",
      "android.permission.READ_MEDIA_AUDIO",
      "android.permission.READ_EXTERNAL_STORAGE",
      // Phone & Contacts
      "android.permission.CALL_PHONE",
      "android.permission.READ_CALL_LOG",
      "android.permission.READ_CONTACTS",
      "android.permission.WRITE_CONTACTS",
      // SMS
      "android.permission.SEND_SMS",
      "android.permission.READ_SMS",
      // Location
      "android.permission.ACCESS_FINE_LOCATION",
      "android.permission.ACCESS_COARSE_LOCATION",
      // System Settings
      "android.permission.WRITE_SETTINGS",
      // Calendar
      "android.permission.READ_CALENDAR",
      "android.permission.WRITE_CALENDAR",
      // Alarm
      "com.android.alarm.permission.SET_ALARM",
      // Camera (flashlight)
      "android.permission.CAMERA",
      // Bluetooth (Android 12+)
      "android.permission.BLUETOOTH_CONNECT",
    ];
    for (const perm of needed) {
      if (!permissions.some((p) => p.$?.["android:name"] === perm)) {
        permissions.push({ $: { "android:name": perm } });
      }
    }
    mod.modResults.manifest["uses-permission"] = permissions;

    // Add <queries> for X/Twitter package visibility (Android 11+)
    const queries = (mod.modResults.manifest as any).queries ?? [];
    const ttsService = "android.intent.action.TTS_SERVICE";
    if (!queries.some((q: any) => q.intent?.some((intent: any) =>
      intent.action?.some((action: any) => action.$?.["android:name"] === ttsService)))) {
      queries.push({ intent: [{ action: [{ $: { "android:name": ttsService } }] }] });
    }
    const xPackage = { package: [{ $: { "android:name": "com.twitter.android" } }] };
    if (!queries.some((q: any) => q?.package?.some((p: any) => p.$?.["android:name"] === "com.twitter.android"))) {
      queries.push(xPackage);
    }
    // WhatsApp package visibility (Android 11+)
    const whatsAppPackage = { package: [{ $: { "android:name": "com.whatsapp" } }] };
    if (!queries.some((q: any) => q?.package?.some((p: any) => p.$?.["android:name"] === "com.whatsapp"))) {
      queries.push(whatsAppPackage);
    }
    (mod.modResults.manifest as any).queries = queries;

    const appMetaData = mainApp["meta-data"] ?? [];
    const envMetaData = [
      {
        name: "GOOGLE_MAPS_API_KEY",
        value: process.env.GOOGLE_MAPS_API_KEY,
      },
      {
        name: "GOOGLE_SEARCH_API_KEY",
        value: process.env.GOOGLE_SEARCH_API_KEY,
      },
      {
        name: "GOOGLE_SEARCH_CX",
        value: process.env.GOOGLE_SEARCH_CX,
      },
    ];
    for (const entry of envMetaData) {
      if (!entry.value) continue;
      if (!appMetaData.some((m: any) => m.$?.["android:name"] === entry.name)) {
        appMetaData.push({
          $: {
            "android:name": entry.name,
            "android:value": entry.value,
          },
        } as any);
      }
    }
    mainApp["meta-data"] = appMetaData;

    const activities = mainApp.activity ?? [];
    if (
      !activities.some(
        (a) =>
          a.$?.["android:name"] ===
          ".core.PermissionRequestActivity"
      )
    ) {
      activities.push({
        $: {
          "android:name": ".core.PermissionRequestActivity",
          "android:exported": "false" as any,
          "android:excludeFromRecents": "true" as any,
          "android:finishOnTaskLaunch": "true" as any,
          "android:theme": "@android:style/Theme.Translucent.NoTitleBar" as any,
        },
      } as any);
    }
    mainApp.activity = activities;

    // Declare AccessibilityService
    const services = mainApp.service ?? [];
    if (
      !services.some(
        (s) =>
          s.$?.["android:name"] ===
          ".accessibility.DigiEyeAccessibilityService"
      )
    ) {
      services.push({
        $: {
          "android:name": ".accessibility.DigiEyeAccessibilityService",
          "android:exported": "false" as any,
          "android:permission":
            "android.permission.BIND_ACCESSIBILITY_SERVICE",
        },
        "intent-filter": [
          {
            action: [
              {
                $: {
                  "android:name":
                    "android.accessibilityservice.AccessibilityService",
                },
              },
            ],
          },
        ],
        "meta-data": [
          {
            $: {
              "android:name":
                "android.accessibilityservice",
              "android:resource": "@xml/accessibility_service_config",
            },
          },
        ],
      } as any);
    }
    mainApp.service = services;

    // Write accessibility_service_config.xml
    const resXmlDir = join(
      mod.modRequest.platformProjectRoot,
      "app/src/main/res/xml"
    );
    mkdirSync(resXmlDir, { recursive: true });
    writeFileSync(
      join(resXmlDir, "accessibility_service_config.xml"),
      `<?xml version="1.0" encoding="utf-8"?>
<accessibility-service xmlns:android="http://schemas.android.com/apk/res/android"
    android:accessibilityEventTypes="typeAllMask"
    android:accessibilityFeedbackType="feedbackGeneric"
    android:accessibilityFlags="flagReportViewIds|flagRetrieveInteractiveWindows|flagIncludeNotImportantViews|flagRequestFilterKeyEvents|flagRequestAccessibilityButton"
    android:canRetrieveWindowContent="true"
    android:isAccessibilityTool="true"
    android:canPerformGestures="true"
    android:canRequestFilterKeyEvents="true"
    android:notificationTimeout="100"
    android:settingsActivity="com.digieye.MainActivity"
    android:description="@string/accessibility_service_description" />
`
    );

    return mod;
  });
};

const withScreenCaptureService: ConfigPlugin = (config) => {
  return withAndroidManifest(config, (mod) => {
    const mainApp = mod.modResults.manifest.application?.[0];
    if (!mainApp) return mod;

    const services = mainApp.service ?? [];
    if (
      !services.some(
        (s) =>
          s.$?.["android:name"] === ".screencapture.ScreenCaptureService"
      )
    ) {
      services.push({
        $: {
          "android:name": ".screencapture.ScreenCaptureService",
          "android:exported": "false" as any,
          "android:foregroundServiceType": "mediaProjection" as any,
        },
      } as any);
    }

    // Headless JS service for background capture
    if (
      !services.some(
        (s) =>
          s.$?.["android:name"] === ".accessibility.DigiEyeHeadlessService"
      )
    ) {
      services.push({
        $: {
          "android:name": ".accessibility.DigiEyeHeadlessService",
          "android:exported": "false" as any,
          "android:foregroundServiceType": "specialUse" as any,
        },
      } as any);
    }

    // NotificationListenerService for notification capture
    if (
      !services.some(
        (s) =>
          s.$?.["android:name"] ===
          ".accessibility.DigiEyeNotificationListener"
      )
    ) {
      services.push({
        $: {
          "android:name": ".accessibility.DigiEyeNotificationListener",
          "android:exported": "false" as any,
          "android:permission":
            "android.permission.BIND_NOTIFICATION_LISTENER_SERVICE",
        },
        "intent-filter": [
          {
            action: [
              {
                $: {
                  "android:name":
                    "android.service.notification.NotificationListenerService",
                },
              },
            ],
          },
        ],
      } as any);
    }
    mainApp.service = services;

    return mod;
  });
};

const withAccessibilityStrings: ConfigPlugin = (config) => {
  return withStringsXml(config, (mod) => {
    const strings = mod.modResults.resources.string ?? [];
    if (
      !strings.some(
        (s) => s.$?.name === "accessibility_service_description"
      )
    ) {
      strings.push({
        $: { name: "accessibility_service_description" },
        _: "DigiEye reads your screen and helps you navigate your phone using voice commands.",
      } as any);
    }
    mod.modResults.resources.string = strings;
    return mod;
  });
};

export default withDigiEyeConfig;
