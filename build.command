#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
export JAVA_HOME="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
export PATH="$JAVA_HOME/bin:$PATH"
mkdir -p .signing build
if [[ ! -f .signing/inbox-debug.keystore ]]; then
    (umask 077
    keytool -genkeypair -keystore .signing/inbox-debug.keystore -alias inboxdebug \
        -keyalg RSA -keysize 2048 -validity 3650 -dname 'CN=Inbox Debug' \
        -storepass android -keypass android)
fi
python3 scripts/speech.py
./gradlew -DlightSdk.abiFilters=arm64-v8a :tool:testDebugUnitTest :tool:assembleDebug
tools="$ANDROID_HOME/build-tools/36.0.0"
apk=tool/build/outputs/apk/debug/tool-debug.apk
"$tools/zipalign" -c -P 16 4 "$apk"
fingerprint=$("$tools/apksigner" verify --print-certs "$apk" | awk '/^Signer #1 certificate SHA-256 digest: / {print toupper($NF)}')
[[ "$fingerprint" =~ ^[0-9A-F]{64}$ ]]
artifact=build/Capture-$(awk '/^versionName/ {gsub(/"/, "", $3); print $3}' tool/lighttool.toml)
[[ "$artifact" =~ ^build/Capture-[0-9]+\.[0-9]+\.[0-9]+$ ]]
for known in build/Inbox-*-developer-key.txt build/Capture-*-developer-key.txt; do
    if [[ -s "$known" && "$(cat "$known")" != "$fingerprint" ]]; then
        echo 'Signing certificate changed. Restore the original .signing/inbox-debug.keystore.' >&2
        exit 1
    fi
done
cp "$apk" "$artifact-debug.apk"
printf '%s' "$fingerprint" > "$artifact-developer-key.txt"
echo "Built $PWD/$artifact-debug.apk"
