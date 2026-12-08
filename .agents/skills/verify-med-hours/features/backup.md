# Drive backup and privacy

## Sub-features

Google sign-in and sign-out, manual and automatic backup, list refresh, retention, restore preview and confirmation, and the privacy policy.

## How to get to it (user POV)

Open **Backup**. Choose **Connect**, review existing versions, or open **Privacy policy**.

## Driving it with the emulator harness

Verify disconnected controls and navigation in the UI harness. Run the Android instrumentation suite to drive the backup controller with an isolated Drive service and the real SQLite repository. Check deduplication, retention, queued changes, account switches, and rollback on invalid restore.

## Gotchas

Only the Play-signed build on an Android device with a Google account can verify live sign-in and confirm the Cloud project sees pre-existing snapshots.
