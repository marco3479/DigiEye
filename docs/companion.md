# Admin companion

The companion is an optional browser interface for a trusted administrator. The phone user chooses which conversations to share. Use the address of your own home or [cloud backend](deployment.md).

## Pair and share

1. In DigiEye, open **Setup → Admin companion** or **Tools → Conversations**.
2. Choose **Pair for new conversations** or **Pair and share saved conversations too**.
3. Open the companion address in the trusted browser and enter the one-use code within five minutes.
4. If you want alerts, choose **Enable notifications** in the browser. On iPhone, add the companion to the Home Screen and open it from there before enabling alerts. A completion alert contains no conversation text.

Use **Stop sharing and disconnect browser** on the phone to revoke browser access and notifications. Revocation changes browser access. The backend maintains its own recent-history archive for the paired phone. See [how data is handled](architecture.md#data-and-sharing).

## Use the companion on home Wi-Fi

First [install and pair the debug app over USB](getting-started.md). On the Mac that runs the backend, generate a local certificate with the Mac’s private Wi-Fi IPv4 address. The example assumes Wi-Fi is `en0`. Use the appropriate interface for your Mac.

```sh
node server/companion-setup.mjs "$(ipconfig getifaddr en0)"
DIGIEYE_COMPANION=1 npm --prefix server start
```

Open the printed HTTPS address on a device connected to the same network. To trust the companion in a separate admin browser, transfer only the public CA certificate, `server/.env-companion/ca.crt`, directly to that device. Install it using the operating system’s certificate controls. Keep the private keys on the Mac.

To use the paired phone without USB or Metro, build a standalone home APK. The command below assumes an ARM64 handset. The APK embeds the home backend address and the public CA. Use the same signing identity as the paired app to preserve its data on update.

```sh
NODE_ENV=production android/gradlew -p android :app:assembleRelease \
  -PdigieyeHomePhone=true -PreactNativeArchitectures=arm64-v8a
adb -s SERIAL install -r android/app/build/outputs/apk/release/app-release.apk
```

After unplugging, try **Setup → Device pairing → Test voice connection**. Keep the Mac awake and reachable from the phone. If the Mac’s Wi-Fi address changes, regenerate the home certificate and rebuild the APK. If pairing was lost, install the matching debug build, pair it over USB, and apply the home build again.

## Use a local development browser

With companion configuration present, the default browser address on the Mac is `http://127.0.0.1:8744`. Use **Connect the Mac browser** on the phone if a viewer is already paired and you want to preserve its sharing history. For an isolated development backend, `DIGIEYE_COMPANION=loopback` serves the browser only on loopback at the configured companion port plus one. Use ADB reverse for that browser port if opening it on the development handset.
