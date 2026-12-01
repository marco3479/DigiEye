# DigiEye

Local setup, native build commands and credential handling are in [the developer guide](CONTRIBUTING.md). The notes below describe the original app behind the **Original DigiEye controls** button.

## Recovered implementation

## Architecture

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
