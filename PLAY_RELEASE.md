# Google Play release steps

The Android package is `com.medhours.app`. Keep this package name after the first Play release. The `production` EAS profile builds an Android App Bundle (`.aab`); the APK in `apk/` is for local testing and is not the Play artifact.

## Google Drive backup

1. In a Google Cloud project you control, enable the Google Drive API and configure the OAuth consent screen for an external audience. Add only the `https://www.googleapis.com/auth/drive.appdata` scope. Publish the consent configuration before public release; test users alone cannot serve the public app.
2. Create Android OAuth clients for `com.medhours.app` using each relevant **SHA-1** signing fingerprint: local test APK, EAS upload certificate, and the Google Play **app signing** certificate. The Play certificate is available in Play Console after app signing is configured. An Android OAuth client ID is public identification, not an API secret. Do not place a client secret or unrestricted API key in the app.
3. Install a signed test build, connect Google Drive, create a block, wait for the backup to complete, then restore it on a second installation. Repeat using a Play internal test build: Play re-signs the installed app, so a local APK test cannot verify the Play signing fingerprint.
4. The app stores snapshots in the user's hidden Drive app data folder. Android system Auto Backup is disabled; there is no second, implicit backup of the SQLite database. Sign-out does not delete existing Drive snapshots.

The app uses a user OAuth access token and never embeds a developer API key. Drive requests still count against the Google Cloud project's quota. In Cloud Console, monitor Drive API usage and set a billing budget or quota controls appropriate for your account. Google says standard Drive API use currently has no extra cost, but has announced possible charges above standard limits later in 2026; do not assume zero future cost.

## Build and publish

1. Sign in to Expo/EAS (`pnpm dlx eas-cli@18.12.3 login`) and link this repository to the intended Expo project if prompted. Configure and retain the Android upload keystore. The current environment is not signed in to EAS, so the production build has not been run here.
2. Run `pnpm typecheck`, `pnpm lint`, and `pnpm test`.
3. Run `pnpm build:android:play` and upload the resulting `.aab` to Play internal testing. Confirm the bundle targets API 36, uses the intended package, and is signed with the expected upload key. EAS keeps the production version code remotely and increments it for each build. If this app already has a Play release, initialize that remote version with `pnpm dlx eas-cli@18.12.3 build:version:set` before building.
4. In Play Console, complete the store listing, content rating, Data safety declaration, privacy policy URL, and required testing. After pushing this change to the public repository, the privacy policy URL is `https://github.com/omarmir/med-hours/blob/main/PRIVACY.md`; the same policy is available on the app's Backup screen. Verify Google Sign-In and backup/restore from the **Play-installed** build before promoting to production.

Do not upload the repository's old `apk/med-hours-1.0.0.apk` as the Play release. It predates the backup and release changes in this document.
