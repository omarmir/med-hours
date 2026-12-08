# Release Med Hours on Google Play

Use the [store listing copy and images](store/README.md) and the hosted [privacy policy](https://omarmir.github.io/med-hours/privacy-policy.html). The Android package is `com.medhours.app`. Keep that package and use a higher Android version code for each update.

## Configure Google Drive

1. Use the existing `med-hours-517106` Google Cloud project under `omarshirazmir@gmail.com`. Keep the Google Drive API enabled.
2. In Google Auth Platform, set the app name to **Med Hours**, set the support and developer contact email to `omarshirazmir@gmail.com`, and use the hosted privacy policy. Select an external audience and add the `https://www.googleapis.com/auth/drive.appdata` scope. While the consent configuration is in testing, add the accounts that will test backup and restore. Publish the consent configuration before general availability.
3. Create an Android OAuth client for package `com.medhours.app` and the SHA-1 of the **Google Play app signing** certificate. Find the certificate under **App integrity** after setting up Play App Signing. If you also test a sideloaded build, register the SHA-1 of the certificate that signed that build as a separate Android client.
4. Install from the Play test track and connect Drive. Add a sample work block and confirm a snapshot uploads. On a second installation, connect the same Google account and restore the snapshot.

The Android sign-in flow uses the package and signing certificate. It requires no API key, client secret, or hardcoded OAuth client ID. Drive app data belongs to the OAuth app that created it. If an earlier OAuth project holds test snapshots, restore them into the local log under that project before creating fresh snapshots under the new project. [Google Drive app data folders](https://developers.google.com/workspace/drive/api/guides/appdata)

## Build and upload

1. Run `./gradlew testDebugUnitTest lintDebug connectedDebugAndroidTest` and the emulator upgrade harness described in the [README](README.md).
2. Run `./gradlew bundleRelease`. Sign the generated bundle with the existing Med Hours upload key. Use a version code above every previous upload. Keep the existing Play app and Play app signing identity so Android installs the bundle as an update.
3. Verify the signed bundle uses package `com.medhours.app`, targets API 36, and has the expected upload certificate. Install the original release on a Play test device and create sample blocks, a paused timer, and a Drive snapshot. Upgrade in place through Play. Verify the local data, timer, connected account, and existing Drive versions before trying a new backup and restore.
4. Keep Canada and the United Arab Emirates on the closed testing track. After Google grants production access, select Canada as the only production country before publishing.
5. If the Play account requires a closed test for production access, keep at least 12 testers opted in continuously for 14 days, then apply for production access. [Google Play testing requirements](https://support.google.com/googleplay/android-developer/answer/14151465)
