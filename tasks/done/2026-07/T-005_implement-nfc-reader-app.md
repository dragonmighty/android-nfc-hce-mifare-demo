# T-005 Implement NFC reader app

Status: Complete

Depends on: T-003

Spec: `specs/hce-reader-poc.md`

## Goal

Implement an Android Reader Mode app that reads physical-card UIDs and performs the HCE APDU flow for ISO-DEP targets.

## Acceptance criteria

- [x] Reader Mode polls NFC-A and skips automatic NDEF probing.
- [x] The detected NFC-A UID is retained for the current tap.
- [x] ISO-DEP targets receive the approved SELECT AID command.
- [x] Defined AID-not-found responses may use the UID path.
- [x] Any failure after SELECT success is rejected without UID fallback.
- [x] The result and authentication method are visible for POC diagnosis.
- [x] The app is installed and launch-verified on the reader-role device.

## Verification

- Implemented foreground Reader Mode with `FLAG_READER_NFC_A | FLAG_READER_SKIP_NDEF_CHECK`, callback-side UID capture, an app-owned single worker, processing guard, generation-based stale-result suppression, explicit Reset, and pause-time cancellation/`IsoDep` closure.
- Implemented UID output as uppercase hex without byte reversal or a fixed UID length. MIFARE sector access and MIFARE key authentication are deliberately absent; physical MIFARE cards use Android's anticollision `Tag.id` path.
- Implemented the exact shared SELECT and AUTH commands with a 3000 ms timeout before each transceive. Only an exact data-free `6A82` SELECT response permits UID fallback; SELECT transport/protocol failures are `ERROR`, and every failure after exact `9000` is `HCE_REJECTED`.
- Implemented a one-mapping private credential registry, repeated P-256/SPKI/credential-ID validation, exact challenge-bound `SHA256withECDSA` verification, and single-use challenge consumption.
- Implemented the exact debug-only enrollment Activity/actions/extras/result lines and atomic one-value preference storage. The release merged manifest omits `EnrollmentActivity`.
- Local JVM tests cover UID lengths/order, exact `6A82` routing, SELECT and post-SELECT failure classes, exact commands/timeouts, valid and altered signature inputs/keys/IDs, response reuse, all enrollment storage outcomes, processing guard, cancellation/close, stale resource rejection, and concurrent claims.
- `./gradlew :reader-app:testDebugUnitTest :reader-app:testReleaseUnitTest :reader-app:lintDebug :reader-app:assembleDebug :reader-app:assembleRelease --rerun-tasks`: `BUILD SUCCESSFUL`; debug and release each passed 12 tests with zero failures/errors/skips; lint had zero errors.
- `./gradlew :reader-app:build --rerun-tasks`: `BUILD SUCCESSFUL`.
- Merged-manifest inspection confirmed NFC permission/required feature in both variants, `EnrollmentActivity` in debug, and its absence in release.
- `git diff --check` passed.
- Independent review found an early-return challenge-copy wipe gap and an `onPause`/worker-submit race. Both were fixed with whole-verification `finally` wiping and guarded `RejectedExecutionException` handling; re-review found no new issues.
- Independent post-fix verification ran debug/release tests, builds, and lint with `--rerun-tasks`: all 177 tasks succeeded, each variant passed 12 tests, lint had zero errors, and merged manifests/APKs reconfirmed debug-only enrollment. The two remaining lint warnings (POC icon and spec-required NFC feature) are non-blocking.
- The debug enrollment entry point is intentionally exported per the accepted POC spec and therefore callable by other apps on a debug test device; release omits it. This is an accepted debug-build limitation, not a production enrollment boundary.
- Integration review identified a fast-worker race in which `clearResources` could run before `attachFuture`, allowing the callback to retain the completing Future. `AttemptGate` now records `workerFinished` under the same monitor as generation/resource state, so even the `FutureTask` window before `isDone=true` cannot resurrect it. A deterministic regression test models that exact ordering with an intentionally not-yet-done Future.
- Reader JVM coverage was expanded to every defined non-success SELECT status plus unknown/malformed results (all `ERROR`, never UID), every defined non-success AUTH status plus unknown/malformed/transport results (all `HCE_REJECTED`), and reset/pause-equivalent generation invalidation where stale completion cannot clear or publish over a newer attempt.
- Post-improvement local verification ran `./gradlew :reader-app:testDebugUnitTest :reader-app:testReleaseUnitTest :reader-app:assembleDebug :reader-app:assembleRelease :reader-app:lintDebug :reader-app:lintRelease --rerun-tasks`: `BUILD SUCCESSFUL`, 177/177 tasks; debug and release each passed 16 tests with zero failures/errors/skips; both lint variants had zero errors. `git diff --check` passed.
- Independent race/status/generation re-review confirmed the monitor handshake closes the real FutureTask transition window, the new tests are deterministic, and no downgrade or stale-generation gap remains.
- Independent post-change verification reran the same six Gradle targets with 177/177 tasks executed and confirmed both 16-test suites, APKs, and lint variants pass. Direct Android main-looper/real-`IsoDep` lifecycle integration remains outside the lightweight JVM boundary and is deferred to serialized device verification.
- Serialized physical-device verification installed the latest debug APK with role-targeted `adb install -r` on the reader-role device, confirmed NFC on and screen `ON_UNLOCKED`, and found no package crash entries. Visible UI inspection and ADB confirmed `com.example.nfcpoc.reader/.MainActivity` foreground.
- Before registration, the UI showed `READY` with `NO_CREDENTIAL`. The debug `EnrollmentActivity` then produced exactly the expected fixed result for each unattended case: `NOT_ENROLLED`, `INVALID_BUNDLE`, `CREDENTIAL_ID_MISMATCH`, initial and idempotent `SUCCESS`, `ALREADY_ENROLLED`, `REPLACED`, `CLEARED`, a second `NOT_ENROLLED`, and final `SUCCESS` restoring the card credential. The temporary alternate private key remained process-local and no full enrollment bundle was recorded.
- The UI showed the final enrollment success result. After force-stop and restart, its refreshed UI tree contained exactly the registered `READY` prompt, ADB confirmed the Main Activity resumed, and the app-private preference file remained present, demonstrating mapping persistence.
- With the registered Main Activity foreground, `dumpsys nfc` recorded `reader_mode_change` for `com.example.nfcpoc.reader` with flags `129`, matching `FLAG_READER_NFC_A | FLAG_READER_SKIP_NDEF_CHECK`.
