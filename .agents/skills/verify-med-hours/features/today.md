# Work log and timer

## Sub-features

Day selection, timer start, pause, resume, cancel and stop, manual add, edit and delete, time validation, overlap prevention, and daily units.

## How to get to it (user POV)

Open **Today**. Use the date arrows or **Add**, or use the timer buttons.

## Driving it with the emulator harness

Run the upgrade harness. It checks visible timer and day totals before and after upgrade, drives the timer controls and manual editor, then queries the SQLite rows. JVM tests cover daylight saving, midnight splitting, and rounding. Instrumentation checks overlap rollback and older schema migration.

## Gotchas

The Expo release includes time after the final pause when a timer is stopped while still paused. Keep this expectation in parity tests until the product behavior changes.
