# Contributing to DigiEye

Changes to the Android app, backend, tests, and documentation are welcome. Start with [Getting started](docs/getting-started.md) for a development build and [Architecture and data flow](docs/architecture.md) for the code map.

## Report a bug

Open an [issue](https://github.com/marco3479/DigiEye/issues/new/choose) with the app version or commit, Android version, handset or emulator model, and the smallest reproducible set of steps. For an accessibility issue, describe what you heard, what you expected to hear, and where you were in the interaction. Use fictional names and test data. Send security-sensitive reports through [private vulnerability reporting](SECURITY.md).

## Run checks

From the repository root, install both sets of dependencies and run the deterministic checks. They do not need Android or provider credentials.

```sh
npm ci
npm ci --prefix server
npm test
npm run typecheck
```

For Android changes, [generate the native project](docs/getting-started.md#build-and-pair), then compile the debug app and the instrumentation test APK. This command targets ARM64.

```sh
android/gradlew -p android :app:assembleDebug \
  :accessibility-capture:assembleDebugAndroidTest -PreactNativeArchitectures=arm64-v8a
```

Run instrumentation with `:accessibility-capture:connectedDebugAndroidTest` on a development device or emulator with synthetic data. For microphone input, actual speaker output, and provider behavior, use the [voice acceptance suite](scripts/voice/README.md). The live suite can incur provider charges. Report which checks used an emulator and which used a physical device.

## Publish updates through pull requests

1. Start a focused branch from the latest public `main` in a clean checkout. When bringing in changes from a private development checkout, copy the intended source files and preserve the public configuration defaults.
2. Review the complete staged diff, including new files and binary metadata. Run a local secret scan before pushing. Keep keys, personal recordings, transcripts, and deployment settings in private storage.
3. Run the checks relevant to the change. Open a pull request against `main` and summarize what changed, what passed, and any behavior that still needs device testing.
