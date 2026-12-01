# DigiEye

DigiEye is a voice-first Android assistant for blind users. It can read accessible screen content, navigate apps, create notes and voice memos, and help with calls and messages. A paired browser companion lets an administrator review conversations the phone user chooses to share.

The Android app uses Expo, React Native, and native Kotlin modules. It detects the wake phrase on-device and uses a paired backend for live voice. The [developer guide](CONTRIBUTING.md) covers local setup, phone pairing, optional account connections, and deployment.

```sh
npm ci
npm ci --prefix server
npm test
npm run typecheck
```

DigiEye is released under the [MIT License](LICENSE). Included third-party materials retain their original notices.
