---
name: verify-med-hours
description: Verify Med Hours Android screens, SQLite upgrades, and Google Drive backup or restore before shipping changes.
---

# Verify Med Hours

Use a disposable, rootable Android emulator with Google APIs. Use the serial of the emulator you started and check that it has no Med Hours data before running the upgrade harness.

## Launch and inspect

1. Run `./gradlew assembleDebug testDebugUnitTest lintDebug assembleDebugAndroidTest` with JDK 17 and the Android SDK.
2. Start an isolated AVD with `-read-only -no-snapshot`. Use `adb -s SERIAL shell getprop sys.boot_completed` and wait for `1`.
3. Run `adb -s SERIAL shell pm list packages com.medhours.app`. An empty result means the upgrade harness can install the original app. Check that the device clock and timezone agree with the host.

## Drive and capture evidence

From the repository root, run:

```sh
python3 tests/android_e2e.py --serial SERIAL \
  --legacy /path/to/expo-1.0.0-test-signed.apk \
  --native app/build/outputs/apk/debug/app-debug.apk \
  --evidence /path/to/evidence
```

Sign both test APKs with the same test key. Never use a real user database for the fixture. The harness installs the legacy APK, loads synthetic rows into its database, checks the old UI, installs the native APK as an update, and compares every persisted field. It continues through the [feature map](features/README.md).

Run `ANDROID_SERIAL=SERIAL ./gradlew connectedDebugAndroidTest` for isolated SQLite and Drive workflow checks. Verify the published signing identity and live Google authentication with the [release guide](../../../PLAY_RELEASE.md) before promoting to production.

## Cleanup

Stop the emulator you started with `adb -s SERIAL emu kill`. Keep the screenshots, database comparison, and test output outside the emulator.
