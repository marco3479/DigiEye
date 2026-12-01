#!/usr/bin/env bash
set -euo pipefail
umask 077
cd "$(dirname "$0")/../.."
version="${1:?Usage: bash scripts/play/build.sh VERSION_CODE}"
cloud_origin="${DIGIEYE_CLOUD_ORIGIN:?Set DIGIEYE_CLOUD_ORIGIN to your HTTPS Vercel origin}"
export JAVA_HOME="${JAVA_HOME:-/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home}"
export ANDROID_HOME="${ANDROID_HOME:-/opt/homebrew/share/android-commandlinetools}"
export PATH="$JAVA_HOME/bin:$PATH"
store="$PWD/.env-play"
mkdir -p "$store"
export DIGIEYE_UPLOAD_STORE="$store/upload.p12"
if [[ ! -f "$DIGIEYE_UPLOAD_STORE" && ! -f "$store/password" ]]; then
  openssl rand -hex 32 > "$store/password"
  export DIGIEYE_UPLOAD_PASSWORD="$(cat "$store/password")"
  keytool -genkeypair -keystore "$DIGIEYE_UPLOAD_STORE" -storetype PKCS12 -alias digieye-upload \
    -keyalg RSA -keysize 3072 -validity 10000 -dname "CN=DigiEye Upload" \
    -keypass:env DIGIEYE_UPLOAD_PASSWORD -storepass:env DIGIEYE_UPLOAD_PASSWORD
fi
test -s "$DIGIEYE_UPLOAD_STORE" && test -s "$store/password"
export DIGIEYE_UPLOAD_PASSWORD="$(cat "$store/password")"
export NODE_ENV=production
android/gradlew -p android --init-script "$PWD/scripts/play/signing.gradle" :app:bundleRelease \
  "-PdigieyePlayVersion=$version" "-PdigieyeCloudOrigin=$cloud_origin" -PreactNativeArchitectures=arm64-v8a
jarsigner -verify android/app/build/outputs/bundle/release/app-release.aab
