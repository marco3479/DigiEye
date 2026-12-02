# Deployment and connected accounts

Start with the [paired development build](getting-started.md). For a phone on the same Wi-Fi network as the Mac, use the [standalone home build](companion.md#use-the-companion-on-home-wi-fi). The cloud option below uses your own Vercel project and private Blob store. DigiEye’s backend serves one paired phone setup and its trusted browser, with one set of connected accounts.

## Deploy a cloud backend

1. Install the backend dependencies with `npm ci --prefix server`. Run `node server/stage-cloud.mjs` from the repository root. It prints a temporary directory containing the deployable functions, the companion site, and their dependencies.
2. Link that directory to your Vercel project. Configure a private Blob store and set `OPENAI_API_KEY`, `DIGIEYE_DEVICE_SHA256`, and the Blob credentials in the production environment. The backend uses `VERCEL_PROJECT_PRODUCTION_URL` for browser requests and OAuth redirects. Set `DIGIEYE_CLOUD_ORIGIN` to the full HTTPS origin, without a trailing slash, to override it.
3. Initialize the archive and optional service state in the private store before pairing a cloud companion. Then deploy the staged directory and open the companion over HTTPS.
4. For a cloud-enabled home APK, add `-PdigieyeCloudOrigin=https://your-project.vercel.app` to the [standalone build command](companion.md#use-the-companion-on-home-wi-fi). Replace that example URL with the origin of your own deployment. On the phone, open **Setup → Device pairing → Test voice connection**.

The cloud endpoint uses `DIGIEYE_DEVICE_SHA256` to verify the derived device credential. Calculate the lowercase hex HMAC-SHA256 of the UTF-8 string `digieye-vercel-voice-v1`, using the paired device token as the UTF-8 HMAC key. Then take the SHA-256 hex digest of that lowercase hex string. Keep both values in private configuration.

### Initialize an empty archive

From `server/`, with the private store’s `BLOB_READ_WRITE_TOKEN` in your shell environment, run this once for a fresh store. The archive write refuses to overwrite an existing archive. The service-state initializer retains any existing service state.

```sh
node --input-type=module <<'JS'
import { put } from '@vercel/blob';
import webpush from 'web-push';
import { archivePath } from './cloud-history.mjs';
import { initializeServices } from './cloud-state.mjs';

await initializeServices({});
await put(archivePath, JSON.stringify({
  sessions: [],
  vapid: webpush.generateVAPIDKeys(),
}), { access: 'private', allowOverwrite: false, contentType: 'application/json' });
JS
```

To migrate an existing local archive, use [`server/import-history.mjs`](../server/import-history.mjs) instead of the empty archive write. It copies and verifies transcripts and the assistant name, and browser pairing starts fresh on the cloud origin. [`server/import-services.mjs`](../server/import-services.mjs) initializes service state and can import existing Gmail and coding credentials from local files. Run migration commands only for the private deployment intended to hold that data.

### Cloud behavior

- `/api/voice` exchanges offers for live voice. WebRTC audio flows between the phone and OpenAI. The endpoint also handles readback, public lookup, review replies, and memo transcription up to 4,000,000 bytes.
- `/api/services` handles connected accounts and larger memo transcriptions up to 24 MiB. The backend uses temporary private 3 MB parts for those recordings and attempts cleanup after transcription. Abandoned parts expire after one day.
- `/api/archive` handles paired conversation history. On a completed cloud conversation, a background assessment can attach observations and suggestions to the private history. The paired browser displays them and records the administrator’s decisions.

See [Vercel environment variables](https://vercel.com/docs/environment-variables/system-environment-variables) and [private Blob storage](https://vercel.com/docs/vercel-blob/private-storage) for platform configuration.

## Optional account connections

| Service | Backend variables | Redirect path | Start local consent |
| --- | --- | --- | --- |
| Google Docs | `DIGIEYE_GOOGLE_CLIENT_ID`, `DIGIEYE_GOOGLE_CLIENT_SECRET` | `/oauth/google` | `npm --prefix server run connect -- google` |
| Gmail | `DIGIEYE_GOOGLE_CLIENT_ID`, `DIGIEYE_GOOGLE_CLIENT_SECRET` | `/oauth/gmail` | `npm --prefix server run connect -- gmail` |
| X | `DIGIEYE_X_CLIENT_ID`, `DIGIEYE_X_CLIENT_SECRET` | `/oauth/x` | `npm --prefix server run connect -- x` |

Provide client secrets for confidential OAuth clients. For local development, configure `server/.env.local`, restart the backend, and register the applicable redirect paths on `http://127.0.0.1:8787` unless you configured a different port. For a cloud backend, register the paths on your deployment origin and connect the account from the phone’s **Setup** screen.

Enable the Google Docs API and the Drive file scope for document export. Enable the Gmail API for reading mail or composing drafts. Gmail has its own consent and token state even when it shares the Google client configuration. The Gmail API tool creates drafts for review. Sending and complex attachments are handled in the mail app. X API timeline and mention reads are disabled on the cloud backend unless `DIGIEYE_X_PAID_READS=1`. The phone can also read the installed X app when it is unlocked and has the appropriate access.

## Google Play internal builds

The Play edition uses `com.digieye.family` alongside the base app’s `com.digieye`. The bundle command requires an explicit cloud origin and an increasing version code.

```sh
DIGIEYE_CLOUD_ORIGIN=https://your-project.vercel.app bash scripts/play/build.sh VERSION_CODE
```

The bundle is written to `android/app/build/outputs/bundle/release/app-release.aab`. Keep the local upload key and password in the ignored, private `.env-play` directory and back them up securely. Use Play App Signing for the internal track.

To transfer data from a paired base app, build and install its update with `-PdigieyePlayCertificate=FINGERPRINT`, using the Play **app signing key certificate SHA-256** from Play Console. Then install the Play edition on the same phone. In the base app, open **Setup → Device pairing → Transfer to Play edition** and choose **Copy setup**. End active calls or recordings first. The base app verifies the installed Play edition’s signing identity before it grants temporary access to the transfer. Test pairing, memo playback, and a previous conversation before retiring the base app.
