# Architecture and data flow

DigiEye has three components. The Android app drives the conversation and runs phone actions. The backend authenticates the paired phone and connects to providers. The optional browser companion reads conversations authorized for sharing.

```mermaid
flowchart TD
    accTitle: DigiEye system connections
    accDescr: The Android app and the admin browser send paired requests to the backend. Live audio goes directly between the app and OpenAI.
    Phone[Android app] -->|Paired requests| Backend[Node.js or Vercel backend]
    Browser[Admin browser] -->|Paired history requests| Backend
    Backend -->|History and receipts| Archive[Conversation archive]
    Backend -->|Provider requests| Providers[Provider APIs]
    Phone <-->|Live WebRTC audio| Voice[OpenAI]
```

## Code map

| Location | What it owns |
| --- | --- |
| [`src/screens/LiveScreen.tsx`](../src/screens/LiveScreen.tsx) and [`src/live/`](../src/live/) | React Native conversation UI, session and transport state, interruptions, spoken reviews, and tool dispatch. |
| [`modules/accessibility-capture/android/`](../modules/accessibility-capture/android/) | Kotlin services and adapters for local wake recognition, Android permissions, app and screen interactions, calls, memos, and device storage. |
| [`plugins/`](../plugins/) | Expo configuration for Android permissions, manifest entries, and native build wiring. The `android/` app project is generated during prebuild. |
| [`server/start.mjs`](../server/start.mjs) and [`server/api/`](../server/api/) | The local backend and cloud endpoints. Both use [shared voice request handling](../server/voice-request.mjs). |
| [`server/companion/`](../server/companion/) and [`server/conversation-history.mjs`](../server/conversation-history.mjs) | Browser UI, conversation history and recall, pairing, and notification state. |
| [`scripts/voice/`](../scripts/voice/) | Disposable-emulator voice journeys, synthetic caller input, speaker verification, and latency checks. |

## Multi-step phone tasks and hosted coding

For multi-step phone tasks, scripts yield named actions and resume with the result each action reports. These actions go through the same Android permission, lock-state, and review paths as direct actions. The local backend can run scripts in QuickJS. Supported Android devices can run them in AndroidX JavaScriptSandbox.

For [hosted coding](using-digieye.md#hosted-coding), the [backend sends the requested programming task](../server/work.mjs) to a coding agent in an isolated sample workspace. The backend tracks the session for status requests, follow-ups, and cancellation. The phone can read back the reported file changes and test results. The workspace has access to its own project files.

## Data and sharing

| Data | Where it goes |
| --- | --- |
| Wake phrase | Vosk runs recognition on the phone. An active live conversation sends audio over WebRTC to OpenAI. |
| Screen context | When requested during a live session, accessible text from the relevant screen can be sent to the voice service. Android and the app’s permission and lock checks govern access. |
| Notes, memos, and remembered details | Stored in app-private phone storage. A live request may use selected content as context. An explicit export, provider action, or cloud transcription can send the requested data to the relevant service. |
| Conversation history | The configured backend keeps up to 30 recent conversations, including transcript text and selected phone receipts. Local history is stored on the development host. Cloud history uses private Blob storage. Browser pairing controls which conversations a browser can read. |
| Memo audio | A memo is a separate recording saved on the phone. For cloud transcription, longer recordings can use private temporary Blob parts that expire after a day if left behind. |
| API keys and OAuth tokens | The paired backend stores credentials for the current voice flow and optional connections. The phone holds its own pairing credential. |

Conversation transcripts may include recognition errors or text from a reply interrupted during playback. The conversation archive stores text and receipts. Memos have their own audio files. Review which conversations a browser can access in **Tools → Conversations**. See [companion pairing and revocation](companion.md#pair-and-share) or [report a security concern](../SECURITY.md).

The original app is available from **Tools → Original DigiEye controls** for historical comparison. It has a separate voice and setup path. [Recovered implementation notes](../CLAUDE.md)
