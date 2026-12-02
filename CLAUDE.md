# DigiEye

See [Getting started](docs/getting-started.md) to build and pair the current app and [Architecture and data flow](docs/architecture.md) for its code map. The notes below describe the original app behind the **Original DigiEye controls** button.

## Recovered implementation

- `src/screens/` — React Native UI (SetupScreen, StatusScreen, SettingsScreen)
- `modules/.../digieye/core/` — Orchestrator, IntentParser, ConversationState, DigiEyeIntent
- `modules/.../digieye/voice/` — VoiceInput (Android STT), VoiceOutput (OpenAI TTS), AudioCues
- `modules/.../digieye/adapters/` — FileAdapter (MediaStore), XAdapter (a11y tree parsing)
- `modules/.../digieye/accessibility/` — AccessibilityService, Expo bridge module
- `plugins/` — Expo config plugin (permissions, manifest)
- `android/` — Generated, gitignored

## Key Decisions

- Expo (not bare RN) for OTA updates and simpler builds
- Android SpeechRecognizer for STT (no Whisper dependency)
- GPT-4o function calling for intent parsing
- X reads via accessibility tree, not X API
- OpenAI TTS for voice output

## Historical plan

The original phone-command requirements are in `tasks/prd-phone-commands.md`.
