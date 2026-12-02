<img src="assets/icon-192.png" width="88" height="88" alt="">

# DigiEye

**A voice-first Android assistant for blind users.**

Ask DigiEye to read accessible screen content, find a setting, take a note, or help with a call or message. The wake phrase is recognized on the phone. A paired backend connects the app to live voice services, and an optional browser companion lets a trusted person review conversations the phone user shares.

[Build from source](docs/getting-started.md) · [Use DigiEye](docs/using-digieye.md) · [Contribute](CONTRIBUTING.md)

## What you can try

- **Navigate by voice.** Say “Hey Digi,” then ask “What’s on this screen?” or “Open Settings and find the list of apps.” Screen assistance depends on the controls each app exposes through Android accessibility.
- **Capture an idea.** Ask DigiEye to take a note, or say “Record” for a voice memo you can replay from the phone’s library.
- **Keep in touch.** Ask for help with calls and messages. DigiEye can read back the recipient and the proposed action before it proceeds.
- **Share a conversation.** Pair a trusted browser and choose whether it can see new conversations or saved ones too.

## Get started

DigiEye is available here as source code. To try it, build the native Android app, run the Node.js backend, and pair the phone or emulator. The live conversation path requires an OpenAI project key on the backend. You can run the offline tests without a key or an Android device.

| If you want to… | Start here |
| --- | --- |
| Install a development build and pair Android | [Getting started](docs/getting-started.md) |
| Learn wake phrases, permissions, and spoken tasks | [Using DigiEye](docs/using-digieye.md) |
| Set up the browser companion or use the phone over home Wi-Fi | [Admin companion](docs/companion.md) |
| Connect optional accounts or deploy your own cloud backend | [Deployment and connected accounts](docs/deployment.md) |
| Trace how the app, backend, and companion work together | [Architecture and data flow](docs/architecture.md) |

## Get involved

Read the [contribution guide](CONTRIBUTING.md) or [report a bug](https://github.com/marco3479/DigiEye/issues/new/choose). For security-sensitive reports, use the [private reporting instructions](SECURITY.md).

DigiEye is licensed under the [MIT License](LICENSE). Included third-party components retain their original notices.
