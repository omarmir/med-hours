# Med Hours

Med Hours is an Android time-tracking app for recording direct and indirect work blocks. It is built with Expo, React Native, TypeScript, Expo Router, React Native Paper, and local SQLite persistence.

For Google Drive setup and Play release steps, see [PLAY_RELEASE.md](PLAY_RELEASE.md). The app's [privacy policy](PRIVACY.md) is also available from its Backup screen.

## APK

The [older test APK](apk/med-hours-1.0.0.apk) predates the current backup and privacy changes. Build a fresh APK for device testing. Google Play requires the production app bundle profile described in [PLAY_RELEASE.md](PLAY_RELEASE.md).

## Features

- Track direct and indirect time blocks.
- Start, pause, stop, and cancel the active timer.
- Add, edit, and delete manual blocks.
- Split stopped timers across midnight.
- Prevent overlapping blocks on the same date and type.
- Calculate daily direct units from total daily direct minutes.
- Calculate recommended indirect capacity from raw direct minutes.
- Show monthly direct and indirect summaries with cap status.
- Store data locally with SQLite. No patient names, client identifiers, or clinical notes are stored.

## Development

Install dependencies:

```bash
pnpm install
```

Start the Expo development server:

```bash
pnpm start -- --host lan
```

Run on Android:

```bash
pnpm android
```

Run checks:

```bash
pnpm typecheck
pnpm lint
pnpm test
```

## Building An APK

This project has an EAS profile for APK builds:

```bash
pnpm build:android:apk
```

The generated APK can be installed on a test device. Do not use the older committed APK to verify the current release.
