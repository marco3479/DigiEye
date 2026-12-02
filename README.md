<img src="assets/icon-192.png" width="88" height="88" alt="">

# DigiEye

**Use your Android phone by voice.**

DigiEye is an open-source assistant for hands-free phone use. Tell it what you want to get done. It can open apps, read accessible screen content, work through several steps in a supported task, and tell you what it found or did.

[Build from source](docs/getting-started.md) · [Use DigiEye](docs/using-digieye.md) · [Contribute](CONTRIBUTING.md)

## What you can try

- **Find a setting.** Say “Find out how long my screen stays on before it times out.” DigiEye can open Settings, find the relevant control, and read the current value aloud.
- **Capture an idea.** Say “Add garlic to my shopping note” while you cook, or record a voice memo to replay later.
- **Send a text.** Say “Text Alex that I’ll be ten minutes late.” DigiEye reads back the recipient and message so you can approve or cancel.

## Designed for accessible phone use

Spoken screen summaries and confirmations make DigiEye useful for blind and low-vision users. If limited hand mobility or dexterity makes tapping, swiping, or typing difficult, a single spoken request can take several gestures out of a task. The same controls are useful whenever your hands are occupied.

DigiEye can handle supported tasks you might otherwise do one step at a time. Keep the Android accessibility tools that suit you, including [TalkBack, Voice Access, and Switch Access](docs/using-digieye.md#using-digieye-with-android-accessibility-tools). Available actions depend on Android permissions and the controls each app exposes.

## Get started

DigiEye is available here as source code. To try it, build the native Android app, run the Node.js backend, and pair the phone or emulator. The wake phrase is recognized on the phone. Live conversations use a paired backend and require an OpenAI project key. The optional browser companion lets a trusted person review the conversations you choose to share. You can run the offline tests without a key or an Android device.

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
