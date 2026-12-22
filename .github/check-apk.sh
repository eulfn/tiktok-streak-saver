#!/usr/bin/env bash
# Collects the built APKs in out/ and fails when one could not replace the installed app or has grown.
set -euo pipefail
tools=$(ls -d "$ANDROID_HOME"/build-tools/3* | sort -V | tail -1)
certificate=678a661e1526e642e3ace6d0550fc2b6b8b2f5ff624cc18eafa1375a3a637b82   # certificate of every 4.x release
budget=$((1024 * 1024))
mkdir -p out
for type in release bench; do
  apk=$(ls app/build/outputs/apk/$type/*.apk)
  size=$(stat -c %s "$apk")
  "$tools/aapt2" dump badging "$apk" | grep -E '^package|^sdkVersion|^targetSdk'
  echo "$type: $size bytes" | tee -a "${GITHUB_STEP_SUMMARY:-/dev/null}"
  [ "$size" -le "$budget" ] || { echo "::error::$type APK is $size bytes, the limit is $budget"; exit 1; }
done
if [ -f feener.keystore ]; then
  actual=$("$tools/apksigner" verify --print-certs app/build/outputs/apk/release/*.apk | grep -m1 -oE '[0-9a-f]{64}')
  [ "$actual" = "$certificate" ] || { echo "::error::Signed with $actual, so existing users could not update"; exit 1; }
fi
cp app/build/outputs/apk/release/*.apk "out/Feener-v$VERSION.apk"
cp app/build/outputs/apk/bench/*.apk "out/bench-v$VERSION.apk"   # not named Feener-*, so the updater can never pick it
