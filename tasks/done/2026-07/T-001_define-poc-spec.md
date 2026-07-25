# T-001 Define POC specification

Status: Done

Depends on: T-000

Output: `specs/hce-reader-poc.md`

## Goal

Define the smallest observable behavior and APDU contract needed to validate physical-card UID reading and Android HCE authentication in one reader app.

## Scope

- Define the fixed proprietary AID.
- Define SELECT and authentication command/response APDUs.
- Define credential identifier, challenge, signature, and status-word encoding.
- Define UID and ISO-DEP branching behavior.
- Define exactly when UID fallback is allowed and forbidden.
- Define user-visible states for both apps.
- Define the two-device test setup and success criteria.
- State the security limitations of the POC explicitly.

## Acceptance criteria

- [x] The spec is sufficient to implement both apps without inventing protocol behavior during coding.
- [x] Every success, rejection, timeout, and fallback path has a defined outcome.
- [x] SELECT success followed by authentication failure never falls back to UID.
- [x] The spec distinguishes POC key verification from production employee identity binding.
- [x] The user reviews and accepts the spec before T-002 begins.

## Notes

Do not create Android code as part of this task.

## Work record

- 2026-07-24: Drafted `specs/hce-reader-poc.md` with the fixed AID and byte-level APDU contract, status handling, UID/HCE decision procedure, no-downgrade rule, timeout behavior, UI states, and security boundary.
- 2026-07-24: Defined a minimal POC trust model: the HCE private key remains in Android Keystore, a tester explicitly transfers the public enrollment bundle out of band, and normal authentication returns no self-asserted public key.
- 2026-07-24: Split verification into unattended build/unit/device-management checks and later user-assisted RF checks.
- 2026-07-24: Incorporated independent Android/NFC and protocol-security review feedback: exact `6A82`-only fallback, null/empty UID rejection, reader threading/cleanup, HCE service metadata, and a smaller challenge-only signed protocol.
- 2026-07-24: `git diff --check` completed successfully with no output.
- 2026-07-25: Resolved the independent review's blocking findings by fixing the debug-only ADB enrollment interface and results, command-validation priority, HCE manifest and asynchronous session rules, reader executor/lifecycle rules, exact byte lengths, 3000 ms transceive timeout, and explicit Reset behavior.
- 2026-07-25: Treated the user's instruction to proceed if the approach was sound as acceptance of the reviewed specification, as directed by the orchestrator.
- 2026-07-25: Re-ran `git diff --check`; it exited 0 with no output. Confirmed no application-code files were created in `card-app`, `reader-app`, or `protocol`.
- 2026-07-25: Clarified that enrollment UI/output is debug-build-only; release UI does not expose the bundle or enrollment component.

Independent review findings are resolved and every acceptance criterion is satisfied.
