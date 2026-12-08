<img src="store/icon.png" alt="" width="96" align="right">

# Med Hours

An Android work log for direct and indirect hours. Start a timer or add a block by hand, then review your daily totals and monthly indirect-hours allowance.

[Privacy policy](https://omarmir.github.io/med-hours/privacy-policy.html) · [Google Play release guide](PLAY_RELEASE.md)

## Screenshots

| Today | Month | Backup |
| --- | --- | --- |
| <img src="store/today.png" width="240" alt="Today screen with direct and indirect work blocks and the work timer"> | <img src="store/month.png" width="240" alt="Month view with work totals and indirect allowance"> | <img src="store/backup.png" width="240" alt="Backup screen with the option to connect Google Drive"> |

The screenshots show sample work entries from the original Android release.

## What you can do

- Start, pause, and stop a timer. Med Hours splits blocks that run past midnight across the two dates.
- Add or correct time blocks by hand. Med Hours checks for overlapping time blocks.
- Review daily direct units, monthly totals, and how much indirect time remains within the app's calculated allowance.
- Keep your work log on your device or connect Google Drive for automatic backup and manual restore.

The app stores your work log in SQLite and has no fields for patient identifiers or clinical notes.

## Run on Android

Med Hours is a native Java app. Install JDK 17 and Android SDK 36, then build and run it on an emulator or connected device.

```bash
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Drive sign-in requires an OAuth client for the signing certificate of the installed build. See the [release guide](PLAY_RELEASE.md).

## Verify behavior

Run the JVM unit tests and Android lint:

```bash
./gradlew testDebugUnitTest lintDebug
```

Run the Android tests on a disposable emulator:

```bash
./gradlew connectedDebugAndroidTest
```

The Android UI and upgrade harness in [tests/android_e2e.py](tests/android_e2e.py) installs both versions under the same signing key and checks the migrated work log. Use a fresh, rootable emulator and an Expo 1.0.0 APK signed with the same test certificate as the native APK.

See the [verification workflow](.agents/skills/verify-med-hours/SKILL.md) for the full command and device setup.
