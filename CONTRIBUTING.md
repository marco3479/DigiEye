# Developing DigiEye on Android

DigiEye opens on a voice-first Android screen built with stable Expo SDK 55, React Native 0.83 and native WebRTC. The standalone home build reaches the paired Mac over Wi-Fi. Development builds use Metro and the USB or emulator bridge. The OpenAI project key and optional Google and X credentials live on the Mac.

## Start a development session

Use Node 20.19.4 or later in the 20.x series, Java 17 and an Android device or emulator. For Android development install platform 36, Build Tools 36.0.0, NDK 27.1.12297006 and CMake 3.22.1. The commands below use an example ARM64 virtual device named `DigiEye_API_36`. In terminals that use the Android tools, set:

```sh
export JAVA_HOME=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home
export ANDROID_HOME=/opt/homebrew/share/android-commandlinetools
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$PATH"
```

1. From the repository root, run `npm ci` and `npm ci --prefix server`. Copy `server/.env.example` to `server/.env.local` and set `OPENAI_API_KEY` in that ignored file.
2. Start the backend in its own terminal with `npm --prefix server start`. It listens on loopback port 8787.
3. Start the emulator with `"$ANDROID_HOME/emulator/emulator" -avd DigiEye_API_36`. For a physical phone, enable USB debugging, connect it with a data cable, and accept the Android authorization prompt.
4. Run `adb devices` and use its serial in place of `SERIAL` below. Run `npm run android -- --device SERIAL` to install the debug app and start Metro. On a fresh checkout run `npm run android:prebuild` first.
5. From another terminal run `npm --prefix server run pair -- SERIAL` and `adb -s SERIAL reverse tcp:8081 tcp:8081`. Repeat after reinstalling a fresh copy or reconnecting USB. Pairing transfers a local development token to app-private storage and forwards port 8787.
6. In the administrator’s **Conversation** tab, choose **Talk to DigiEye** and grant microphone access. Try “Create a note called Saturday ideas. Write 'bring fresh bread'.” End the session and choose **Read current note**. The accessible **Type a request** control uses the same tool path during a voice session.

Metro reloads JavaScript during development. Rebuild the APK after Kotlin changes. Run `npm run android:prebuild` after modifying the Expo config plugin. Under **Tools**, the **Original DigiEye controls** button opens the recovered UI for comparisons. Its separate setup and voice pipeline predate device pairing.

### Standalone home Wi-Fi build

Pair the debug app once using step 5. Generate the home certificate with `node server/companion-setup.mjs "$(ipconfig getifaddr en0)"` and start the backend with `DIGIEYE_COMPANION=1 npm --prefix server start`. Build and install the standalone app from the project root:

```sh
NODE_ENV=production android/gradlew -p android :app:assembleRelease -PdigieyeHomePhone=true -PreactNativeArchitectures=arm64-v8a
adb -s SERIAL install -r android/app/build/outputs/apk/release/app-release.apk
```

This local pilot uses the same signing identity as the paired development app. The update keeps app data, bundles the JavaScript interface, and trusts the home certificate for the phone API. The handset must share a reachable network with the awake Mac. Reserve the Mac’s Wi-Fi address in the router or regenerate the certificate and rebuild if that address changes. After unplugging, open **Phone setup → Device pairing → Test voice connection**. Check for **Connected to the DigiEye server**, then try a voice conversation. For a fresh install or a lost pairing, install the matching debug build, pair, and apply the home build again.

### Vercel voice service

Deploy DigiEye to your own Vercel project. The phone sends cloud voice requests to `/api/voice` on your deployment. Voice setup, continuation, readback, review replies, public lookup, and memo transcription up to 4,000,000 bytes use this service. Live audio flows between the phone and OpenAI. The phone uses the saved assistant name for each session. The deployed services endpoint handles Gmail, Google Docs, X OAuth, the script interpreter for earlier releases, hosted coding jobs and larger memos up to 24 MiB. Larger audio uploads use private 3 MB parts, which expire after a day if abandoned. Completed transcription requests delete their parts. X timeline and mentions API reads are disabled by default. The phone can read the installed X app when unlocked.

The cloud build sends history updates and recall requests to the authenticated archive endpoint. Open the admin companion at your deployment’s HTTPS origin. The production-only private Blob store keeps the last 30 sessions. Browser pairing codes expire after five minutes. In **Tools → Conversations**, choose **Pair for new conversations** or **Pair and share saved conversations too**. A browser receives generic completion alerts after enabling notifications. On iPhone, add the companion to the Home Screen and open it there to enable alerts.

From Play build 4, the handset executes agent-written JavaScript in AndroidX JavaScriptSandbox on supported WebView providers. Scripts yield named phone actions and resume with their receipts. The same Android permissions, lock-state checks and spoken reviews apply to scripted actions. The device API exposes battery, power and storage measurements. The production voice endpoint negotiates these capabilities with the phone. Run `npm run test:voice -- VoiceJourneys.test_voice_written_phone_script VoiceJourneys.test_spoken_batch_home_permission` to exercise the speaker and recoverable Home cleanup on a disposable emulator.

The archive scores completed sessions using the DigiEye OpenAI project after it saves the terminal history packet. A conditional storage write claims each review so duplicate packets share one job. Suggestions, evidence, tests and admin decisions are kept in private history and shown to the paired browser. If a request fails the companion can retry it. Approving a suggestion enables copying its brief to Codex.

The one-time import in `server/import-history.mjs` requires access to the target private Blob store. It copies transcript lines, timestamps and the assistant name, verifies the copy, and refuses to overwrite an existing archive. The browser pairs again for the new origin.

To stage an update, run `node server/stage-cloud.mjs`. It prints a fresh directory containing the function and its runtime dependencies. Link that directory to the existing Vercel project and deploy it to production. Set `OPENAI_API_KEY` and `DIGIEYE_DEVICE_SHA256` in the deployment environment. The backend uses `VERCEL_PROJECT_PRODUCTION_URL` for browser requests and OAuth redirects. Set `DIGIEYE_CLOUD_ORIGIN` to your full HTTPS origin to override it. The verifier is the SHA-256 hex digest of the lowercase hex HMAC-SHA256 of the UTF-8 string `digieye-vercel-voice-v1`, keyed by the UTF-8 paired device token. The original home token stays on the Mac and phone.

For a cloud-enabled home APK, add `-PdigieyeCloudOrigin=https://your-project.vercel.app` to the standalone home build command above. Android uses its normal system HTTPS trust for the cloud and the paired CA for the home endpoint. On the phone, **Phone setup → Device pairing → Test voice connection** should show **Connected to DigiEye on Vercel** even when the Mac server is stopped.

## Try hands-free across apps

Pair the unlocked handset and start the backend and Metro as above. Open **Phone accessibility settings** and enable DigiEye to let it inspect and use accessible controls. Return to DigiEye, choose **Enable Hey Digi across apps**, grant microphone access and allow notifications for the off switch. Wait for DigiEye to announce that hands-free is on. Go to Android Home. Say **“Hey Digi”**, wait for the greeting, then say **“Open Settings and find the list of apps.”** Continue with **“What’s on this screen?”**

Wake detection uses the bundled English Vosk model locally. An active voice session can send the requested screen’s accessible text to the voice service. Android lock and permission screens and sensitive accessibility fields are excluded from screen actions. Custom-drawn controls may expose little information. “End the voice session” returns to waiting for the wake phrase. “Turn off hands-free,” the DigiEye control, and the Android notification action stop hands-free. Re-enable after force-stop, closing the task or reboot. With hands-free off, ordinary sessions end when leaving DigiEye. The first native build fetches and verifies the pinned 39 MB wake model. The phone uses the copy in the APK.

## Run checks

```sh
npm test
npm run typecheck
cd android
./gradlew :app:assembleDebug :accessibility-capture:connectedDebugAndroidTest -PreactNativeArchitectures=arm64-v8a
```

Run the Android tests on a development device with synthetic data. They exercise the real Contacts provider and intercept call, SMS and WhatsApp destinations. The ARM64 flag matches this Mac's emulator and modern ARM64 phones. `npm --prefix server run check:live` opens and closes a brief billable API session to check project access.

Run the microphone-driven acceptance suite with `npm run test:voice`. It starts a fresh virtual phone and includes an independent simulated caller, speaker transcription, Android state checks and failure scenarios. See [voice test coverage and interpretation](scripts/voice/README.md).

## Optional account connections

The primary screen works with local notes and device actions before linking an outside account. Google Docs export and X mentions use separate OAuth clients. For Google enable the Google Docs API, configure the OAuth consent screen and request the Drive file scope. For X enable OAuth 2.0 user authorization and mentions access for the developer app.

| Service | Backend environment | OAuth redirect URI | Start consent on this Mac |
| --- | --- | --- | --- |
| Google | `DIGIEYE_GOOGLE_CLIENT_ID`, plus `DIGIEYE_GOOGLE_CLIENT_SECRET` for a confidential client | `http://127.0.0.1:8787/oauth/google` | `npm --prefix server run connect -- google` |
| X | `DIGIEYE_X_CLIENT_ID`, plus `DIGIEYE_X_CLIENT_SECRET` for a confidential client | `http://127.0.0.1:8787/oauth/x` | `npm --prefix server run connect -- x` |

Add those values to `server/.env.local`, restart the backend, run the consent command and open its URL in a browser on the Mac. Google creates a fresh document from the selected local note. X mentions carry stable post IDs. Posting and replying open the X composer for the user to finish. Provider tokens, the pairing token and the hosted coding session ID are excluded from Git.

## Code map

| Location | Responsibility |
| --- | --- |
| `src/screens/LiveScreen.tsx`, `src/live/` | Audible session state, interruption, local action review, delegated tools and durable document edits |
| `modules/accessibility-capture/android/` | Android contacts, calls, SMS, WhatsApp, calendar, audio capture, shortcuts and device storage |
| `server/start.mjs`, `server/tools.mjs` | Authenticated WebRTC session exchange, transcription and tool declarations |
| `server/work.mjs`, `server/providers.mjs` | Hosted coding sessions, Google Docs and X |
| `plugins/`, `modules/screen-capture/` | Android manifest configuration and recovered screen-capture functionality |

The backend serves one development user with one shared pairing token and one selected coding session. The local build uses the development backend for voice and provider access. A cloud-enabled build uses the configured HTTPS deployment.

## Review conversations from a phone on home Wi-Fi

On the Motorola, **Tools → Conversations** shows speech transcriptions, selected phone receipts and local confirmation prompts. The development Mac keeps the latest 30 conversations in private storage at `server/.env-companion/history.json`. It receives text during live sessions. Speech recognition can mishear words, and a provider transcript can include words interrupted during playback. There is no conversation audio archive. Memos are a separate feature.

For an isolated USB development backend, `DIGIEYE_COMPANION=loopback` serves the browser companion on the Mac loopback interface using the port in that backend's private companion network configuration plus one. Forward that browser port to the development handset with ADB reverse to open it there too. In the app, **Setup → Admin companion** and **Tools → Conversations** open the same pairing screen. Choose new conversations or include saved conversations, then enter the five-minute code in the browser. The development browser uses its own cookie and the development backend's own history.

To start the companion on this Mac, run the following from the project root. Use the Mac’s Wi-Fi network interface for the first command. The standalone home build uses this HTTPS listener for paired phone requests.

```sh
node server/companion-setup.mjs "$(ipconfig getifaddr en0)"
DIGIEYE_COMPANION=1 npm --prefix server start
```

1. Transfer the **public** `server/.env-companion/ca.crt` directly from this Mac to your admin phone and trust it for this local HTTPS service. Keep all key files on the Mac. On iOS, install the certificate profile and enable trust under **Settings → General → About → Certificate Trust Settings**. On Android use the credential settings to install a CA certificate for your browser. Re-run setup if the Mac's Wi-Fi address changes.
2. With both devices on the home network, open the HTTPS address shown by setup. On the Motorola choose **Tools → Conversations → Pair my admin browser**. Enter the one-use code in the browser within five minutes. Pairing shares conversations begun afterward. **Stop sharing and disconnect browser** revokes that browser and its notifications.
3. Choose **Enable notifications** in the companion. On iPhone, first add the site to the Home Screen and open it there. The browser receives a generic completion alert without conversation text. Open the companion on the home network to read the conversation. The Mac must be awake and connected. The regular voice backend continues to bind to loopback.

On the development Mac, use **http://127.0.0.1:8744**. This loopback origin supports service workers without relying on a LAN certificate. If a viewer is already paired, use **Tools → Conversations → Connect the Mac browser** to preserve its sharing history. The physical admin phone uses the HTTPS Wi-Fi address.

## Try general phone use

From Android Home say **Hey Digi**, wait for **“Hi! How can I help?”**, and ask **“Are you using the earpiece or the speakerphone?”** Then ask **“Switch to the earpiece”** or **“Use speakerphone.”** Starting a session prefers an attached communication headset, then the speaker. **“Bye Digi”** ends the conversation and leaves the local wake listener ready. **“Turn off hands-free”** also stops the wake listener.

For an unfamiliar question, try **“Find out how long my screen stays on before it times out.”** The agent can discover Settings pages on this handset, open Settings, search or navigate, and read the actual screen. The **Phone tasks** section in Setup lets the administrator grant contacts, calling, SMS and calendar access in advance. Android may restrict some message permissions.

For work that benefits from branching or repetition, try **“Look at this screen and write a little script to list the switches that are on.”** Agent-written JavaScript runs in QuickJS on the paired Mac. Its generator yields phone actions that execute on the handset, receives their actual results, and can decide the next step. Each step uses the same Android permission and action-review path as a direct tool call. Ending the voice session prevents further phone actions. A run has a five-minute lifetime and a 32-action budget.

While hands-free is on, either “Hey Digi” or “Hi Digi” starts voice behind the lock screen. Try a public news request, interrupt it with “Can you still hear me?”, then say “All right, thanks. Bye, Digi.” Wait for the closing cue and try the other wake phrase. Public web search, spoken help, call-audio routing, dictating a new note and starting a new voice memo work while locked. Say “Record.” After “Okay, recording” and the short tone, speak and pause as long as you need. Say “Stop recording” or “I’m all done recording” as a separate instruction. The phone saves the audio and its on-device transcript. Ask to hear it or make it into a file. You can also select a recording in Library to see its transcript. You can also use Save recording on the hands-free notification or press Volume Down three times with DigiEye accessibility enabled. When Android requires authentication, DigiEye asks for unlock before reading existing private data. With a swipe-only screen, direct actions such as listing contacts or DigiEye Home can run immediately. Screen assistance needs the app to be visible, so it may ask the user to swipe. Re-arm hands-free in the foreground after an app update, force-stop or reboot.

The live agent can converse while a web lookup is pending. Stateful phone workflows keep their order; audio controls and public lookups from independent delegations can finish separately. A slow tool gives an audible progress cue during silence. Conversation history includes public source links, time spent waiting for the lookup and the durations of script interpreter requests and phone actions.

### Voice trials for personal memory and communication apps

- Say “Remember for future conversations that my writing project is called Silver Orchard.” End the conversation, start another, and ask what the project is called. Try correcting it and asking Digi to forget it. Durable memories are indexed by topic and label in the app’s private Android database. An unlocked voice session receives up to eight recent entries as reference. Digi can search and page through the rest. Past test transcripts are never imported into this notebook.
- During a long conversation, the phone carries the first goal, a short list of older statements and phone receipts, and the latest turns into the next voice connection at a quiet point. A pending confirmation or tool action delays the handoff. This working context expires with the conversation. The admin transcript is archived separately, with updates sent in bounded batches.
- In **Phone setup → Communication apps**, check which apps Android can launch and which access is available. **Notification access** allows active previews. Cleared notifications, full chats and feeds require reading the installed app or a connected account. Screen reading needs hands-free, accessibility access and access to the signed-in app. Try “Read my WhatsApp chats,” “Read the next post in my Facebook feed,” or “Draft a post in X and read it back.”
- For direct Gmail access, enable the Gmail API in the Google Cloud project for the development OAuth client. Add the redirect URI `http://127.0.0.1:8787/oauth/gmail` (adjust the port if configured). Run `npm --prefix server run connect -- gmail` and select the phone user's account. Gmail has separate tokens and consent for mail reading and draft composition. Try “Find the latest email about my appointment” and “Draft an email for me to review.” Complex drafts with attachments or multiple recipients are edited in the Gmail app. The Gmail API tool never sends mail.
- For X, configure the X OAuth client as described above and run `npm --prefix server run connect -- x`. Timeline availability depends on that account’s API access. Facebook, Messenger, Instagram and personal WhatsApp use the phone’s own app session.
- A reviewed outgoing cellular call requests speakerphone when no private audio device is connected. Say “Call on speaker” to request it explicitly or “Call privately” to request the private route. Android Telecom owns the final call output.

## Google Play internal releases

The Play build uses `com.digieye.family` alongside the pilot package `com.digieye`. Build the signed ARM64 bundle with `DIGIEYE_CLOUD_ORIGIN=https://your-project.vercel.app bash scripts/play/build.sh VERSION_CODE`. Increment the code for every release. The upload key and password are kept in the ignored, owner-only `.env-play` directory; keep a private backup. The output is `android/app/build/outputs/bundle/release/app-release.aab`. Use Play App Signing for the internal track and invite the Google account used by Play Store on the Motorola.

For the first transfer, copy the **app signing key certificate SHA-256** from Play Console → App integrity. Build the in-place pilot APK with `-PdigieyePlayCertificate=FINGERPRINT` in addition to the existing cloud pilot flags. Install the pilot update preserving data, then install the private Play test on the same phone. In the original app use **Phone setup → Device pairing → Transfer to Play edition**, then **Copy setup**. End any active recording or conversation first. The old app checks the installed recipient's signing identity before granting temporary access to the on-device transfer. Audio, transcripts, notes, files, memories and cloud pairing stay on the handset. Turn off the old wake listener, grant Android permissions to the Play edition and enable hands-free there. Verify playback, voice and a prior conversation before retiring the original. Enable auto-update on DigiEye's Play Store page.

Register `/oauth/gmail`, `/oauth/google` and `/oauth/x` on your deployment origin as OAuth callback paths for the applicable clients. Google Docs needs its own sign-in for files created with DigiEye. Cloud coding currently uses OpenAI’s hosted sample workspace. Its latest session reference survives function restarts.

## Publish updates through pull requests

Start a branch from the latest public `main`. When moving changes from a development checkout that contains device or pilot data, copy only the files needed for the update into a clean checkout of the public repository. Keep keys, personal recordings, transcripts, and deployment settings in private storage. Inspect the complete staged diff, including new files and binary metadata, and run a local secret scan before pushing the branch. Run the checks above, then open a pull request against `main` and record what passed and what still needs device testing.
