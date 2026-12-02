# Getting started

Build DigiEye, pair a phone or emulator over ADB, and make a first voice request. The commands below use a terminal in the repository root unless shown otherwise.

## Prerequisites

- Node.js 20.19.4 or later in the 20.x series, npm, and Java 17.
- Android SDK Platform 36, Build Tools 36.0.0, NDK 27.1.12297006, CMake 3.22.1, and Platform Tools. Set `JAVA_HOME` and `ANDROID_HOME` to your JDK and SDK installations, and put `adb` on your `PATH`.
- An Android emulator or an Android phone with USB debugging enabled. Start the emulator or connect the unlocked phone and accept its USB debugging prompt.
- An OpenAI project key with access to the live voice endpoint for a voice session. The development backend keeps the key in `server/.env.local`.

## Build and pair

1. Clone the repository and install the app and backend dependencies.

   ```sh
   git clone https://github.com/marco3479/DigiEye.git
   cd DigiEye
   npm ci
   npm ci --prefix server
   cp server/.env.example server/.env.local
   ```

2. Set `OPENAI_API_KEY` in `server/.env.local`. Keep that file local. Start the backend in its own terminal.

   ```sh
   npm --prefix server start
   ```

   The development backend listens on `127.0.0.1:8787` by default.

3. Generate the native project and install the debug app. Replace `SERIAL` with the device or emulator identifier shown by `adb devices`. Leave Metro running.

   ```sh
   adb devices
   npm run android:prebuild
   npm run android -- --device SERIAL
   ```

4. In a separate terminal, pair the app and forward Metro.

   ```sh
   npm --prefix server run pair -- SERIAL
   adb -s SERIAL reverse tcp:8081 tcp:8081
   ```

   Pairing writes a development pairing token into app-private storage and forwards the phone's port `8787` to the backend. Repeat this step after reinstalling the app or reconnecting USB if the forwards are gone.

5. In DigiEye, open **Conversation**, choose **Talk to DigiEye**, and allow microphone access. Try “Create a note called Saturday ideas. Write ‘bring fresh bread.’” Ask DigiEye to read the note back, then choose **End voice session**.

Metro reloads JavaScript changes during development. Rebuild after Kotlin or Android resource changes. Regenerate the native project after changes to the Expo config plugin. The first native build downloads and verifies the checksums of the offline speech models.

## If voice does not connect

| Symptom | Check |
| --- | --- |
| ADB shows `unauthorized`, or multiple devices are present | Unlock the phone, accept the debugging prompt, and use the same `SERIAL` in every command. |
| The app opens but Metro is unreachable | Leave Metro running and repeat the `tcp:8081` reverse command. |
| DigiEye says the phone needs pairing | Confirm the backend is running and repeat the pairing command. On the phone, open **Setup → Device pairing → Test voice connection**. |
| The backend reports a provider error | Check the server key and its live voice access. `npm --prefix server run check:live` opens a brief billable session to verify access. |
| Voice works in DigiEye but the wake phrase fails in another app | Follow the [hands-free setup](using-digieye.md#hands-free-across-apps). |

Next, see [Using DigiEye](using-digieye.md) or [set up the optional admin companion](companion.md). For checks and a code map, see [Contributing](../CONTRIBUTING.md).
