# Release Med Hours on Google Play

Use the [store listing copy and images](store/README.md) and the hosted [privacy policy](https://omarmir.github.io/med-hours/privacy-policy.html). The Android package is `com.medhours.app`. Keep that package and use a higher Android version code for each update.

## Configure Google Drive

1. Under `omarshirazmir@gmail.com`, create a Google Cloud project for Med Hours and enable the Google Drive API.
2. In Google Auth Platform, set the app name to **Med Hours**, set the support and developer contact email to `omarshirazmir@gmail.com`, and use the hosted privacy policy. Select an external audience and add the `https://www.googleapis.com/auth/drive.appdata` scope. While the consent configuration is in testing, add the accounts that will test backup and restore. Publish the consent configuration before general availability.
3. Create an Android OAuth client for package `com.medhours.app` and the SHA-1 of the **Google Play app signing** certificate. Find the certificate under **App integrity** after setting up Play App Signing. If you also test a sideloaded build, register the SHA-1 of the certificate that signed that build as a separate Android client.
4. Install from the Play test track and connect Drive. Add a sample work block and confirm a snapshot uploads. On a second installation, connect the same Google account and restore the snapshot.

The Android sign-in flow uses the package and signing certificate. It requires no API key, client secret, or hardcoded OAuth client ID. Drive app data belongs to the OAuth app that created it. If an earlier OAuth project holds test snapshots, restore them into the local log under that project before creating fresh snapshots under the new project. [Google Drive app data folders](https://developers.google.com/workspace/drive/api/guides/appdata)

## Build and upload

1. Run `pnpm typecheck`, `pnpm lint`, and `pnpm test`.
2. Build a release Android App Bundle and sign it with the Med Hours upload key. To use EAS, link the repository to the intended Expo project, configure EAS with the same upload key, then run `pnpm build:android:play`. The production EAS profile increments the remote version code. Set that code to the last uploaded version before the first EAS build if you have previously uploaded a bundle.
3. Verify the signed bundle uses package `com.medhours.app`, targets API 36, and has the expected upload certificate. Upload it to Play internal testing and run the Drive checks above.
4. Complete the Play listing and App content sections, including the content rating, Data safety, and privacy policy. Med Hours stores the time log on device and sends it directly to the user's Drive app data folder when the user enables backup. Google Sign-In provides the connected account name and email. The app has no ads, analytics SDK, or developer-operated backend.
5. Set Canada as the only country on the closed testing track. After Google grants production access, select Canada as the only production country before publishing.
6. If the Play account requires a closed test for production access, keep at least 12 testers opted in continuously for 14 days, then apply for production access. [Google Play testing requirements](https://support.google.com/googleplay/android-developer/answer/14151465)
