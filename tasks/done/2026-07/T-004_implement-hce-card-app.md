# T-004 Implement HCE card app

Status: Complete

Depends on: T-003

Spec: `specs/hce-reader-poc.md`

## Goal

Implement an Android HCE service that exposes the approved AID and responds to the specified authentication APDUs.

## Acceptance criteria

- [x] The app registers the approved proprietary AID.
- [x] SELECT and authentication commands return the specified responses.
- [x] Signing key material is generated and retained in Android Keystore.
- [x] Unsupported or malformed commands return the specified error status.
- [x] The app displays only the minimal state needed for POC diagnosis.
- [x] The app is installed and launch-verified on the card-role device.

## Verification

- Implemented the exact proprietary AID and required HCE service declarations, retained P-256 signing key in Android Keystore, debug-only fixed enrollment bundle display/logging, and minimal diagnostic states.
- Implemented SELECT-gated AUTH on one signing executor with one pending request, monotonically increasing generations, cancellation on SELECT/deactivation, and atomic current-session validation plus response delivery. Malformed/unsupported commands use the shared fixed-priority parser and specified status words.
- JVM tests cover successful SELECT/AUTH, readiness and pending rejection, validation status words, synchronous signer preparation failure, current-session `6F00`, deactivation/re-SELECT stale completion discard, immediate completion, and atomic response delivery versus deactivation.
- Author verification ran `./gradlew :card-app:testDebugUnitTest :card-app:testReleaseUnitTest :card-app:lintDebug :card-app:lintRelease :card-app:assembleDebug :card-app:assembleRelease --rerun-tasks`: `BUILD SUCCESSFUL`; debug and release each passed 13 tests with no failures, errors, or skips; lint reported 0 errors (two accepted POC warnings: no custom icon and required HCE feature).
- Merged debug and release manifests contain the NFC permission, required HCE feature, exported `HostApduService` protected by `BIND_NFC_SERVICE`, and APDU-service metadata. Independent APK inspection confirmed `requireDeviceUnlock=false`, category `other`, and exact AID `F0123456789001`; release code does not display or log the enrollment bundle.
- Initial independent review identified a stale-response race between generation validation and APDU delivery plus an unprotected legacy receiver registration. Delivery is now atomic with invalidation, a concurrency regression test was added, and internal broadcasts are protected by a signature permission with `RECEIVER_NOT_EXPORTED` on supported APIs. Security/Android re-review ran focused debug tests, lint, and both APK builds, confirmed the High finding resolved, and found no new issue.
- Independent post-fix verification reran the full card debug/release test, lint, and assembly command: `BUILD SUCCESSFUL` with 181 tasks; both variants passed 13/13 tests, both lint reports had 0 errors, and both APKs were regenerated. No unresolved T-004 code or unattended-test blocker remained.
- Integration review found that Activity could display `READY` after preparing the credential but before an already-created service's separate executor installed its signer. A synchronized prepared-credential registry now publishes to existing service observers before `prepare()` returns and installs an already-cached credential synchronously for a later service. Three deterministic tests cover observer-before-publish, cached-before-observe, and cancellation. Independent review confirmed no remaining readiness, lock-order, lifecycle, or main-thread crypto issue.
- Final repository-wide `./gradlew build` succeeded with all three modules (`286` actionable tasks: `18` executed, `268` up-to-date).
- `git diff --check` passed.
- Serialized physical-device verification rebuilt the latest source with `./gradlew clean test lintDebug assembleDebug assembleRelease --rerun-tasks` (`BUILD SUCCESSFUL`, 293 tasks), installed the debug APK with role-targeted `adb install -r`, and confirmed package presence on the card-role device.
- The card-role device reported NFC on, `android.hardware.nfc.hce`, screen `ON_UNLOCKED`, and no package crash entries. Visible UI inspection confirmed `com.example.nfcpoc.card/.MainActivity` foreground with `READY`; ADB independently confirmed the same resumed Activity.
- The debug Activity emitted exactly one distinct enrollment bundle with the required three-field prefix/shape after credential preparation. Only its non-secret credential ID was used for cross-device validation; the full bundle and all key material were excluded from task records.
- `dumpsys package` resolved the exported `AttendanceHostApduService` with `BIND_NFC_SERVICE`. `dumpsys nfc` reported the service enabled/on-host, `requireDeviceUnlock=false`, exact static AID `F0123456789001`, and the service as the default route for that AID.
