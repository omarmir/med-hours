<img src="store/icon.png" alt="" width="96" align="right">

# Med Hours

An Android work log for direct and indirect hours. Start a timer or add a block by hand, then review your daily totals and monthly indirect-hours allowance.

[Privacy policy](https://omarmir.github.io/med-hours/privacy-policy.html) · [Google Play release guide](PLAY_RELEASE.md)

## Screenshots

| Today | Month | Backup |
| --- | --- | --- |
| <img src="store/today.png" width="240" alt="Today screen with direct and indirect work blocks and the work timer"> | <img src="store/month.png" width="240" alt="Month view with work totals and indirect allowance"> | <img src="store/backup.png" width="240" alt="Backup screen with the option to connect Google Drive"> |

The screenshots use sample work entries.

## What you can do

- Start, pause, and stop a timer. Med Hours splits blocks that run past midnight across the two dates.
- Add or correct time blocks by hand. Med Hours checks for overlaps between blocks of the same type.
- Review daily direct units, monthly totals, and how much indirect time remains within the app's calculated allowance.
- Keep your work log on your device or connect Google Drive for automatic backup and manual restore.

The app stores your work log in SQLite and has no fields for patient identifiers or clinical notes.

## Run on Android

With Node.js, pnpm, and the Android SDK installed, run:

```bash
pnpm install --frozen-lockfile
pnpm exec expo run:android
```

Use an Android emulator or a connected device. The native build includes the SQLite and Google Sign-In modules. To enable Drive sign-in, register the build's Android signing certificate as described in the [release guide](PLAY_RELEASE.md).

Run the project checks:

```bash
pnpm typecheck
pnpm lint
pnpm test
```
