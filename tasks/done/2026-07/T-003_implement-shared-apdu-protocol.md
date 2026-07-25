# T-003 Implement shared APDU protocol

Status: Done

Depends on: T-002

Spec: `specs/hce-reader-poc.md`

## Goal

Implement the shared AID, APDU encoding, response parsing, and protocol constants required by both apps.

## Acceptance criteria

- [x] Encoding and parsing match the approved spec.
- [x] Status words and malformed messages have explicit outcomes.
- [x] Focused tests cover the protocol messages used by the POC.
- [x] The module contains no Android UI or NFC hardware control.

## Verification

- Implemented the fixed AID, exact 12-byte SELECT and 38-byte AUTH commands, fixed-priority command validation, response/status parsing, credential-ID derivation, exact 74-byte signing input, canonical P-256 ECDSA DER parsing, strict enrollment-bundle/P-256 SPKI validation, and pure reader route decisions.
- Focused JVM tests cover normal, malformed, priority, and boundary cases, including DER lengths 7/8/72/73, exact `6A82`-only UID fallback, and rejection without UID downgrade after AID selection.
- Independent verification ran `./gradlew :protocol:testDebugUnitTest :protocol:testReleaseUnitTest :protocol:lintDebug --rerun-tasks`: debug and release each passed 15 tests with no failures or skips; lint reported no issues.
- Independent read-only review found mutable byte-array constants and non-canonical Base64URL acceptance. Both were fixed with defensive copies and canonical re-encoding checks, regression-tested, and confirmed resolved in re-review.
- Final repository verification ran `./gradlew clean build`: `BUILD SUCCESSFUL` with 258 actionable tasks.
- `git diff --check` passed.
- Protocol source and tests contain no Android UI or NFC hardware imports or control.
