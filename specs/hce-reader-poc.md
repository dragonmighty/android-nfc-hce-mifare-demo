# NFC UID and Android HCE POC specification

Status: Accepted for implementation

## 1. Purpose

This POC validates that one Android reader application can distinguish and handle:

1. a physical NFC-A card, including MIFARE Classic and MIFARE Ultralight, by reading the anticollision UID exposed as Android `Tag.id`; and
2. this project's Android HCE application over NFC-A/ISO-DEP, by selecting a private AID and verifying a signed challenge.

The intended devices are:

- HCE card: one NFC/HCE-capable Android device;
- reader: one NFC reader-capable Android device.

The Mac builds, installs, starts, and collects logs from both applications. NFC traffic itself is exchanged directly between the two phones or between the reader phone and a physical card.

## 2. POC boundary

Included:

- one fixed HCE AID;
- one challenge/signature authentication command;
- a local POC credential registration on the reader;
- NFC-A UID display for physical cards;
- explicit reader and card status displays and diagnostic logs;
- JVM tests for byte encoding, parsing, branching, and signature verification;
- later physical tests with both Android HCE and a MIFARE card.

Excluded:

- a backend, employee directory, attendance recording, or network protocol;
- production enrollment, revocation, key rotation, device attestation, or account recovery;
- reading MIFARE sectors or authenticating with MIFARE keys;
- treating a UID as a cryptographically secure identity;
- NFC-B, NFC-F, NFC-V, peer-to-peer NFC, NDEF features, and RC-S380 integration;
- simultaneous handling of two targets in the RF field;
- background reader operation or broad device compatibility.

The two foreground Activities include only the presentation needed for a clear
portrait-orientation POC demonstration. This does not expand the POC into an
app-store-ready design system or general navigation structure.

## 3. Shared constants and encodings

All multibyte integers are unsigned and big-endian. Byte strings in examples are hexadecimal. APDUs use the ISO/IEC 7816-4 short APDU form. `Le = 00` requests up to 256 response bytes.

| Name | Length | Value or definition |
| --- | ---: | --- |
| Attendance AID | 7 bytes | `F0 12 34 56 78 90 01` |
| Challenge | 32 bytes | Fresh output from `SecureRandom` for every authentication attempt |
| Credential ID | 16 bytes | First 16 bytes of SHA-256 over the DER X.509 SubjectPublicKeyInfo public-key encoding |
| Signing key | n/a | Android Keystore EC key on curve P-256 (`secp256r1`) |
| Signature | variable | ASN.1 DER ECDSA signature produced by `SHA256withECDSA`, normally 70--72 bytes |

The signing input is exactly the following 74-byte concatenation; it is not a textual or JSON encoding:

```text
4E 46 43 2D 48 43 45 2D 50 4F 43 2D 41 55 54 48 2D 76 31
                                        // ASCII "NFC-HCE-POC-AUTH-v1"
F0 12 34 56 78 90 01                    // Attendance AID
credentialId                            // 16 bytes
challenge                               // 32 bytes
```

The lengths are 19-byte domain + 7-byte AID + 16-byte credential ID + 32-byte challenge = 74 bytes. The domain prefix prevents this signature from being interpreted as a signature for another protocol. The reader verifies the exact original challenge and returned credential-ID bytes rather than reconstructing values from UI text.

## 4. APDU contract

### 4.1 SELECT attendance AID

Reader command:

```text
00 A4 04 00 07 F0 12 34 56 78 90 01
```

Fields:

- `CLA = 00`
- `INS = A4`
- `P1 = 04` (select by DF name)
- `P2 = 00` (first or only occurrence)
- `Lc = 07`
- data = Attendance AID

This is an exact 12-byte case-3 short APDU with no `Le`. The selected HCE service returns exactly the 2-byte response `90 00`, with no response data. If Android has no service for the AID, the platform or target is expected to return exactly `6A 82` (file/application not found).

### 4.2 AUTH challenge

Reader command:

```text
80 10 00 00 20
<32-byte challenge>
00
```

`Lc` is fixed at `20` hex (32 decimal), and `Le = 00`. The command fields are `CLA = 80`, `INS = 10`, `P1 = 00`, and `P2 = 00`. The total command length is exactly 38 bytes: 4-byte header + 1-byte `Lc` + 32-byte challenge + 1-byte `Le`.

Successful response data followed by the status word:

```text
<16-byte credentialId>
<DER ECDSA signature>
90 00
```

There is no separate signature-length field: all response-data bytes after the 16-byte credential ID form the DER signature. A P-256 ECDSA DER signature is accepted only when its total DER length is 8--72 bytes, its sequence consumes all remaining response-data bytes, both INTEGERs use canonical positive DER encoding, and `SHA256withECDSA` verification succeeds. Therefore a successful AUTH response is 26--90 bytes total: 16-byte credential ID + 8--72-byte signature + 2-byte status word. Typical signatures are 70--72 bytes. The AID and signing-domain suffix `v1` identify this contract; no version byte is carried on the wire.

### 4.3 Status words

| Status | Card behavior | Reader behavior |
| --- | --- | --- |
| `90 00` | Command completed | Continue with the command-specific response |
| `6A 82` | AID is not available (normally supplied by routing/platform) | Only for SELECT: permit the legacy UID path |
| `6E 00` | Unsupported `CLA` | Reject this tap; never use UID fallback after SELECT succeeded |
| `6D 00` | Unsupported `INS` | Reject this tap; never use UID fallback after SELECT succeeded |
| `6A 86` | Unsupported `P1` or `P2` | Reject this tap; never use UID fallback after SELECT succeeded |
| `67 00` | Missing or malformed request length/data | Reject this tap; never use UID fallback after SELECT succeeded |
| `69 85` | SELECT not completed, key not generated, signer not ready, or another AUTH is pending | Reject this tap; never use UID fallback after SELECT succeeded |
| `6F 00` | Unexpected signing exception after a key and signer were successfully prepared | Reject this tap; never use UID fallback after SELECT succeeded |

An unknown status word is an error. It never authorizes UID fallback. A response shorter than two status bytes, malformed response data, trailing data where none is specified, or an invalid DER signature is an authentication error.

The HCE service validates every command in this fixed priority order:

1. CLA: an unsupported CLA returns `6E 00`.
2. INS within that CLA: an unsupported INS returns `6D 00`.
3. P1/P2: values other than the command's fixed values return `6A 86`.
4. Exact APDU length and structure: missing/extra bytes, wrong `Lc`, unexpected/missing `Le`, or malformed data returns `67 00`.
5. For SELECT only, a structurally valid but different AID returns `6A 82`.
6. For a structurally valid AUTH, session/key/pending readiness is checked and failure returns `69 85`.

No later check may replace a status selected by an earlier validation step.

## 5. Credential registration and trust model

The card app creates its non-exportable P-256 private key in Android Keystore on first use. It derives the credential ID from the corresponding exportable public key as specified above. Reinstallation or app-data clearing may create a new key and therefore a new credential ID.

The normal authentication APDU returns a credential ID and signature only. It does **not** return a public key. The reader looks up the credential ID in a local POC registry and verifies with the already registered public key. A public key supplied during the same untrusted NFC authentication exchange must never be accepted automatically.

For this POC, registration is an explicit, separate, debug-build-only ADB action. The application IDs are `com.example.nfcpoc.card` and `com.example.nfcpoc.reader`.

### 5.1 Enrollment bundle production

After the card debug app has prepared its key, it displays and logs this exact UTF-8 value:

```text
NFC-HCE-POC-ENROLL-v1:<32 uppercase credentialId hex characters>:<unwrapped Base64URL-without-padding X.509 SPKI>
```

The fixed log tag is `NfcPocEnrollment`, and the fixed message prefix is `NFC_POC_ENROLLMENT_BUNDLE=` immediately followed by the bundle. It logs the bundle once whenever the debug main activity reaches `READY`. Release builds do not log or expose the bundle through a debug endpoint. The public bundle is not secret; the private key is never exported or logged.

The unattended harness obtains it from the deterministically selected card device, for example:

```text
adb -s <CARD_SERIAL> logcat -c
adb -s <CARD_SERIAL> shell am force-stop com.example.nfcpoc.card
adb -s <CARD_SERIAL> shell monkey -p com.example.nfcpoc.card 1
adb -s <CARD_SERIAL> logcat -d -s NfcPocEnrollment:I '*:S'
```

Exactly one line beginning with the fixed prefix must be parsed; zero or multiple distinct bundles is a harness failure.

### 5.2 Reader debug enrollment entry point

Only the reader debug manifest contains an exported `com.example.nfcpoc.reader.EnrollmentActivity`. Release builds omit it. It accepts only these explicit actions and extras:

| Contract item | Exact value |
| --- | --- |
| Enroll action | `com.example.nfcpoc.reader.action.ENROLL` |
| Clear action | `com.example.nfcpoc.reader.action.CLEAR_ENROLLMENT` |
| Bundle string extra | `com.example.nfcpoc.reader.extra.ENROLLMENT_BUNDLE` |
| Replace boolean extra | `com.example.nfcpoc.reader.extra.REPLACE` |

For `ENROLL`, the bundle extra is mandatory and `REPLACE` defaults to `false`. The activity Base64URL-decodes and parses one EC P-256 X.509 SPKI, recomputes the 16-byte credential ID, and compares it in constant-time with the bundle ID. It stores exactly one `credentialId -> SPKI` mapping in app-private preferences.

- With no existing mapping, a valid bundle succeeds.
- With the identical mapping already stored, it also succeeds idempotently.
- With a different mapping already stored and `REPLACE=false`, it does not change storage.
- With a different mapping and `REPLACE=true`, it atomically replaces the mapping.
- `CLEAR_ENROLLMENT` ignores extras and removes the mapping if present.

The activity displays exactly one result line and writes the same line with log tag `NfcPocEnrollment`. The fixed result lines are:

```text
NFC_POC_ENROLLMENT_RESULT=SUCCESS:<credentialIdHex>
NFC_POC_ENROLLMENT_RESULT=REPLACED:<credentialIdHex>
NFC_POC_ENROLLMENT_RESULT=INVALID_BUNDLE
NFC_POC_ENROLLMENT_RESULT=CREDENTIAL_ID_MISMATCH
NFC_POC_ENROLLMENT_RESULT=ALREADY_ENROLLED:<existingCredentialIdHex>
NFC_POC_ENROLLMENT_RESULT=CLEARED
NFC_POC_ENROLLMENT_RESULT=NOT_ENROLLED
```

`INVALID_BUNDLE` covers missing/extra fields, wrong prefix, invalid hex/Base64URL, wrong ID length, invalid X.509 encoding, non-EC/non-P-256 keys, and trailing content. A syntactically and cryptographically valid SPKI whose recomputed ID differs uses `CREDENTIAL_ID_MISMATCH`. Clear returns `CLEARED` only when a mapping existed, otherwise `NOT_ENROLLED`.

The unattended harness invokes the explicit component, for example:

```text
adb -s <READER_SERIAL> shell am start -n \
  com.example.nfcpoc.reader/.EnrollmentActivity \
  -a com.example.nfcpoc.reader.action.ENROLL \
  --es com.example.nfcpoc.reader.extra.ENROLLMENT_BUNDLE '<bundle>'
```

Replacement adds `--ez com.example.nfcpoc.reader.extra.REPLACE true`. Clearing uses the same component with action `com.example.nfcpoc.reader.action.CLEAR_ENROLLMENT` and no extras. The harness requires exactly one expected fixed result line from `logcat`; Activity launch success alone is insufficient.

This operator-approved ADB binding is sufficient to demonstrate pinned-key verification, but it is not production employee enrollment or proof that a real employee owns the device. Neither `EnrollmentActivity` nor the normal NFC flow accepts a public key from an AUTH response, and normal NFC APDUs cannot add or replace the registry entry.

## 6. Reader behavior

The foreground reader activity enables Android Reader Mode with `FLAG_READER_NFC_A | FLAG_READER_SKIP_NDEF_CHECK`. A missing enrollment does not disable physical UID reading; it causes only a successfully selected HCE credential to be rejected as unregistered.

`ReaderCallback.onTagDiscovered` does not perform I/O itself. It atomically claims a `processing` guard and enqueues the captured `Tag` onto one app-owned single-thread executor. A callback received while `processing=true` is ignored. The worker owns the active `IsoDep`, challenge, and attempt generation; all UI updates are posted to the main thread only if that generation is still current.

`onResume` creates/starts the worker if necessary, clears the processing guard, shows `READY`, and enables Reader Mode. `onPause` disables Reader Mode, invalidates the attempt generation, cancels the queued/running future, closes the active `IsoDep` to unblock I/O, clears the challenge and processing guard, and shuts down the worker. A worker `finally` block also closes `IsoDep` and clears references. A stale or interrupted worker must not publish a result.

Each accepted terminal result (`PHYSICAL_UID`, `HCE_AUTHENTICATED`,
`HCE_REJECTED`, or `ERROR`) deliberately keeps `processing=true` while it is
shown. Exactly 10,000 ms after that terminal UI is accepted for rendering, the Activity
performs the same safe reset as the visible Reset action: it invalidates the
attempt generation, cancels the queued/running future, closes the active
`IsoDep`, clears the challenge and processing guard, and shows the initial
state. The timer applies only while that presentation remains in the
foreground; if its deadline is reached between main-loop dispatches, the reset
runs at the next main-loop opportunity. `READY`, `READING`, `NFC_DISABLED`, and
`NO_CREDENTIAL` do not schedule this timer.

The delayed callback captures the attempt generation and calls one atomic,
synchronized `resetIfCurrent(attempt)` operation; it must not perform a
separate `isCurrent` check followed by `reset`. Scheduling begins when the
terminal result has been accepted for rendering. A newer state, manual
Reset, `onPause`, `onResume`, or destruction cancels the callback and advances
its token/generation so even a forced late callback is a no-op. A stale timer
or worker must not reset or publish over a newer attempt.

Automatic target-removal detection is still outside this POC. The terminal
screen asks the operator to remove and re-present the target. If a target is
held continuously in the field and Android supplies another callback after the
automatic reset, it is treated as a new attempt with a new generation and, for
HCE, a fresh challenge. It may therefore move immediately from `READY` to
`READING`; the app must never reuse the prior result or challenge.

On `onTagDiscovered(tag)` the reader captures `tag.id` before protocol processing. It formats a nonempty UID as uppercase hexadecimal with two characters per byte and no separators. It does not reverse the byte order. The UID may be 4, 7, or 10 bytes; the reader must not hard-code one length. A null or empty UID cannot produce `PHYSICAL_UID` and is reported as `ERROR`.

The decision procedure is:

```text
detect NFC-A target and capture Tag.id
  |
  +-- IsoDep is absent ------------------------> display PHYSICAL_UID
  |
  +-- IsoDep is present
        |
        +-- connect/transceive SELECT fails ---> display ERROR (no fallback)
        |
        +-- SELECT returns exactly 6A82 -------> display PHYSICAL_UID
        |
        +-- SELECT returns exactly 9000
        |      |
        |      +-- create fresh AUTH request
        |      +-- send AUTH and verify response
        |             |
        |             +-- all checks pass -----> display HCE_AUTHENTICATED
        |             +-- any check fails -----> display HCE_REJECTED
        |
        +-- any other SELECT result ------------> display ERROR (no fallback)
```

Thus UID fallback is allowed only when ISO-DEP is absent or SELECT conclusively returns `6A82`. In particular:

- after SELECT returns `90 00`, no later error may reach the UID path;
- timeout, `TagLostException`, `IOException`, connect failure, malformed SELECT response, and an unknown SELECT status do not prove that the AID is absent and therefore do not allow fallback;
- an unregistered credential, credential-ID mismatch, bad signature, stale response, malformed response, AUTH timeout, and AUTH status other than `90 00` are HCE rejection, not UID authentication.

For AUTH success the reader must verify all of the following:

1. response status is `90 00`;
2. credential ID exists in the local registry;
3. the registered public key hashes to that credential ID;
4. the DER ECDSA signature verifies over the domain, AID, returned credential ID, and exact current challenge;
5. the response belongs to the one currently outstanding challenge and is accepted no more than once.

The reader generates a new challenge for every attempt and discards it after success, failure, target loss, or activity teardown. Freshness comes from the unpredictable, single-use challenge; clocks are not part of this POC.

Set the ISO-DEP timeout to 3000 ms before each SELECT and AUTH transceive to allow for asynchronous Keystore signing and OEM scheduling. A timeout or target removal ends the current tap. `IsoDep` is always closed as described above. The UI returns to its initial state through manual Reset, the 10,000ms terminal reset, or a fresh activity lifecycle, never by inferred target removal.

Physical UID handling in this POC means reporting the UID and physical-card route. There is no employee allowlist. ISO-DEP physical cards such as DESFire also use the UID route only if they conclusively return `6A82` for this project's AID.

## 7. HCE card behavior

The card manifest includes `android.permission.NFC` and `<uses-feature android:name="android.hardware.nfc.hce" android:required="true"/>`. Its `HostApduService` declaration has `android:exported="true"`, `android:permission="android.permission.BIND_NFC_SERVICE"`, an intent filter for `android.nfc.cardemulation.action.HOST_APDU_SERVICE`, and metadata named `android.nfc.cardemulation.host_apdu_service` pointing to its APDU-service XML. That XML sets `android:requireDeviceUnlock="false"`, contains one group with `android:category="other"`, and contains exactly the uppercase AID `F0123456789001`.

The reader manifest includes `android.permission.NFC` and `<uses-feature android:name="android.hardware.nfc" android:required="true"/>`. The intended physical tests keep both screens on and the HCE phone unlocked despite `requireDeviceUnlock=false`, because screen-off, Secure NFC, lock-screen, and OEM routing behavior vary. These screen conditions are test preconditions, not a claim of background/locked support.

The card service maintains a monotonically increasing session generation, a selected flag, and at most one pending AUTH. A valid SELECT starts a new generation, invalidates/cancels any earlier pending work, sets selected, and synchronously returns `90 00`. `onDeactivated` increments the generation, clears selected, cancels and discards the pending future, and clears all per-session data.

Keystore signing runs on one app-owned single-thread executor, never on the `processCommandApdu` main-thread callback. For a valid and ready AUTH, `processCommandApdu` captures the current generation and challenge, marks AUTH pending, enqueues signing, and returns `null`. The worker constructs the exact 74-byte signing input and signs it. It calls `sendResponseApdu(response)` only if the captured generation is still active, selected is still true, and that exact pending AUTH is still current; otherwise it discards the result. A cancellation may not interrupt Keystore code, so the generation check is mandatory. The same check applies before sending `6F 00` for a signing exception.

- A valid SELECT returns `90 00` and makes AUTH eligible for the current activation.
- A valid AUTH before a successful SELECT is rejected with `69 85`.
- A valid AUTH after SELECT signs the exact domain-separated request data using the Android Keystore private key and returns credential ID, signature, and `90 00`.
- A malformed AUTH returns the applicable status from section 4.3 without a signature.
- An unsupported CLA returns `6E 00`; an unsupported INS under a supported CLA returns `6D 00`.
- A syntactically valid AUTH returns `69 85` synchronously if the key was never generated, the signer cannot be prepared, the session is not selected, or an AUTH is already pending.
- An unexpected exception after the key and signer were prepared yields asynchronous `6F 00` only for the still-current session; it is logged without key material or full challenge data and must not crash the service process.

Card Activity result presentation is independent from the HCE security
session. `AUTHENTICATED` and recoverable APDU/session failure presentations
return visually to `READY` exactly 10,000 ms after the terminal UI is accepted
for rendering while that presentation remains foreground/current,
but that UI timer must not call or mutate `HceSessionController`, select or
deactivate the AID, change the service generation, cancel signing, clear
service session data, or synthesize an APDU result. A newer service event
replaces the pending visual reset. `onStop`/destruction cancels it, and
`onStart` restores `READY` when a prepared credential is cached. The callback
captures a monotonically increasing presentation generation and is a no-op
when stale. `UNAVAILABLE` and credential preparation/`KEY_ERROR` failures stay
red until their underlying condition is re-evaluated and do not schedule a
reset. Android's real HCE activation/deactivation callbacks remain the only
owners of RF-session lifetime.

While the Activity is preparing the Keystore credential it displays a distinct
`PREPARING` presentation. This is not an RF authentication state, does not
schedule a terminal timer, and must not be labeled `AUTHENTICATING`.

The service reports `AUTHENTICATING` when a valid AUTH has been accepted for
asynchronous signing. If the RF session deactivates while the last visible
state is `SELECTED` or `AUTHENTICATING`, the Activity reports a recoverable
`FAILED` presentation and schedules its 10,000ms visual reset. Deactivation
must not overwrite an already terminal `AUTHENTICATED` or APDU-error display.

## 8. Demo user interface and visible states

Both apps use one portrait-friendly foreground screen with no menu or
navigation. It is designed to remain legible when both phones are recorded in
one video frame:

- the state name is large, high-weight text and is accompanied by a short
  plain-language description;
- the primary ID is the largest data text on the screen and uses a bold
  monospace face with uppercase hexadecimal grouped left-to-right in groups of
  four characters separated by spaces (for example `04A1 B2C3 D4`), wrapping
  at no more than three groups per line without ellipsis; grouping and wrapping
  are display-only and never change protocol bytes, storage, log values, or
  byte order;
- the card screen displays its own 16-byte credential ID in every state once a
  key is available, retaining that public ID in Activity presentation state
  across subsequent HCE events; the reader displays the UID for `PHYSICAL_UID` and the
  credential ID for `HCE_AUTHENTICATED`; where a failed attempt did not yield a
  verified ID, it explicitly displays `NO VERIFIED ID` rather than a stale
  prior ID or Android's random HCE `Tag.id`;
- `READY` and configuration-ready screens use dark blue `#0B3A67`, processing
  uses blue `#075985`, successful terminal screens use dark green `#0B5D3B`,
  and failure or unavailable screens use dark red `#8B1E2D`. Primary text is
  white, with any secondary foreground chosen to retain required contrast.
  State text and description always communicate the result without relying on
  color alone;
- foreground/background combinations meet WCAG AA contrast for normal text,
  and content remains usable at the system default font scale. State text uses
  38--42sp high-weight type and the ID uses 30sp bold monospace type;
- generous spacing, 20--24dp rounded translucent status/ID surfaces, clear
  typography, edge-to-edge layout with system-bar insets, and a full-screen
  300ms background-color transition provide the modern visual style. The
  vertically centered content is hosted in a `ScrollView`/`LinearLayout` so it
  remains reachable when insets or text sizing constrain the screen. Animation
  must not delay NFC work or the 10,000ms reset; the reset epoch begins when
  terminal presentation is accepted, not when the 300ms animation completes;
- state text is exposed as an accessibility heading and terminal changes use a
  polite live region. Every interactive control has at least a 48x48dp touch
  target;
- implementation stays with the existing Android View approach and platform
  resources. Compose, a design-system dependency, menus, persistence, and a
  generalized state framework are not introduced for this POC.

In a debug build's `READY` state, the exact complete enrollment bundle from
section 5.1 is displayed in a secondary rounded card. It is selectable and
wraps without truncation so it can be copied, but its sizing and placement must
not compete with the primary credential ID in a portrait demo. Release builds
never display any enrollment bundle. The private key, full challenge, and
signature are never displayed.

### 8.1 Generated role illustrations

Each app displays one generated, realistic, polished role illustration near
the top of its existing portrait `ScrollView`, before the status/ID surfaces:

- the card app shows exactly one contactless smart card, without a phone,
  reader, hand, or second card;
- the reader app shows exactly one compact NFC reader, without a card, phone,
  hand, or other object that could make the reader/card roles ambiguous.

Both illustrations are transparent 1536x1024 PNG raster resources on a 3:2
canvas. They contain no words, letters, numbers, logos, trademarks, interface
text, or watermarks. The visible object has clean semi-transparent antialiased
edges;
the canvas corners are fully transparent and no matte, halo, or colored chroma
fringe is visible when composited over any of the blue, green, or red screen
backgrounds from this section.

The final app-owned resources are
`card-app/src/main/res/drawable-nodpi/card_role_hero.png` and
`reader-app/src/main/res/drawable-nodpi/reader_role_hero.png`. Each is used
directly from the packaged APK in debug and release; the image, placement,
scaling, and accessibility behavior do not vary by build type. The apps do not
download, custom-decode, or generate an illustration at runtime; only Android
platform resource decoding is used, with no image-loading or image-generation
dependency.

The image view preserves the 3:2 aspect ratio, uses `CENTER_INSIDE`/
`adjustViewBounds` behavior without cropping or distortion, and is centered at
no more than 280dp wide or 176dp high. It may scale down with available width
but is not enlarged beyond those bounds. The image remains visually secondary
to the 38--42sp state heading and 30sp ID: it must not overlap, obscure, or
reduce those surfaces, nor the debug enrollment bundle, and all content remains
reachable through the existing inset-safe `ScrollView`. This hierarchy must
remain clear at default font scale and in portrait framing that includes both
phones.

The card and reader images expose the respective content descriptions
`Contactless smart card` and `NFC card reader`; they are not marked decorative.
They convey role only and do not replace the visible state text, live-region
announcement, ID, or other non-color status cues.

Image-generation provenance consists of exactly two valid UTF-8 JSON files:
`assets/imagegen/card-role.json` for `card_role_hero.png` and
`assets/imagegen/reader-role.json` for `reader_role_hero.png`. Each file is one
JSON object containing only a nonempty `prompt` string. The object is serialized
with `JSON.stringify` and that exact serialized object is passed as the complete
argument to one separate, new-image generation call; the card and reader are
never generated in a combined call. Any additional image-generation or edit
call requires this contract and its provenance to be updated first. No
credential ID, enrollment bundle, device identifier, or other run-specific
data appears in either prompt or image.

Reader app states:

| Demo state | Color family | Required visible information and transition |
| --- | --- | --- |
| `NFC_DISABLED` | Red | NFC must be enabled; no result ID |
| `NO_CREDENTIAL` | Blue | No registered HCE credential, the ADB enrollment hint in debug builds, and an explicit statement that physical UID reading remains ready |
| `READY` | Blue | Prompt to present a physical card or HCE phone and no stale result ID |
| `READING` | Blue | Target detected and processing; no stale prior ID |
| `PHYSICAL_UID` | Green | Physical/legacy UID route, grouped uppercase UID, removal instruction, and notice of the automatic return to ready |
| `HCE_AUTHENTICATED` | Green | HCE signature route, grouped credential ID, authentication success, removal instruction, and notice of the automatic return to ready |
| `FAILED` | Red | HCE rejection or transport/protocol failure as a concise reason category, explicit no-UID-fallback wording for a post-SELECT HCE rejection, a verified result ID only if verification completed (normally `NO VERIFIED ID`), retry/removal instruction, and notice of the automatic return to ready |

Existing internal `HCE_REJECTED` and `ERROR` outcomes both map to the visible
`FAILED` demo state; their security and logging distinction is retained.
`PHYSICAL_UID`, `HCE_AUTHENTICATED`, and `FAILED` return to the appropriate
initial `READY` or `NO_CREDENTIAL` state exactly 10,000 ms after terminal
presentation is accepted using
the reader reset semantics in section 6. Manual Reset remains available as a
small secondary control for demos and performs the same reset immediately.

Card app states:

| Demo state | Color family | Required visible information and transition |
| --- | --- | --- |
| `UNAVAILABLE` | Red | Device lacks HCE or NFC is disabled; no credential ID if it is unavailable |
| `FAILED` | Red | Keystore preparation failure, rejected APDU, or signing failure with a concise reason; show the grouped own credential ID when it is available |
| `PREPARING` | Processing blue | `Preparing credential`; show an em dash for the ID until it has been generated; no 10,000ms timer |
| `READY` | Blue | HCE service/AID readiness and the grouped own credential ID |
| `AUTHENTICATING` | Blue | The project AID was selected or a challenge is being processed, plus the grouped own credential ID |
| `AUTHENTICATED` | Green | Challenge signing succeeded, grouped own credential ID, and notice of the automatic visual return to ready |

Existing internal `KEY_ERROR` and `APDU_ERROR` reports map to visible `FAILED`,
credential creation maps to `PREPARING`, and `SELECTED` maps to
`AUTHENTICATING`. `AUTHENTICATED` and `FAILED` return
visually to `READY` exactly 10,000 ms after terminal presentation is accepted when the credential
remains available and the failure is an APDU/session result, using the UI-only
semantics in section 7. `UNAVAILABLE` and credential preparation failure remain
until their underlying condition is re-evaluated. A new service event always
supersedes an older timer.

Logs may contain route, internal state, status word, credential ID, UID, and
exception category. They must not contain private-key material. Full challenge
and signature logging is unnecessary and excluded.

### 8.2 Verification boundary

Unattended verification covers formatting and state-to-content/color mapping,
timer replacement/cancellation and stale-callback suppression, reader safe
reset semantics, card UI/session separation, debug/release tests and lint,
build/install/launch, and portrait READY-screen inspection on the intended
devices. Tests use controllable time; they do not wait ten wall-clock seconds.

For the role illustrations, unattended verification additionally:

- parses `assets/imagegen/card-role.json` and
  `assets/imagegen/reader-role.json`, confirms that each root contains only one
  nonempty `prompt` string, and confirms the exact `JSON.stringify` result was
  used for its one separate image-generation call;
- confirms both final `drawable-nodpi` files are decodable 1536x1024 PNGs with
  alpha, fully transparent canvas corners, no embedded text metadata, and no
  duplicate build-type copy;
- confirms the packaged debug and release APKs contain the same app-owned image
  and that source/runtime dependencies contain no network image loader;
- renders or composites each asset over the exact blue, green, and red palette
  values to inspect transparent edges for matte, halo, or chroma fringe and
  visually confirm the absence of text, logos, and watermarks; and
- inspects each installed app's portrait `READY` screen, when the intended
  device is reachable, for the correct one-object role image, uncropped scaling,
  useful accessibility description, and no overlap or competition with the
  state, ID, or card debug bundle.

User-assisted RF verification covers presenting the two phones and a physical
MIFARE card, observing each terminal screen in portrait orientation, confirming
that the large IDs and status are readable in a video framing, and confirming
the 10,000ms return followed by a fresh re-presentation. These
RF/video observations are recorded in T-006/T-007 or a follow-up verification
task and are not substituted by an emulator or a synthetic APDU hook.
The static role illustrations do not change this boundary: unattended READY
inspection cannot replace the RF terminal-state, 10-second return, or repeat-tap
observations.

Timer unit tests use a small scheduler interface backed by Android `Handler` in
production and a controllable fake in tests. They assert no transition at
9,999 ms, transition at 10,000 ms, rescheduling/cancellation, a deliberately
invoked old callback, manual reset/pause/newer-attempt races, reader atomic
`resetIfCurrent`, and that the card callback performs no HCE-session mutation.

## 9. Security limitations

- MIFARE UID is observable and often cloneable. UID reporting proves only that the compatibility path works; it is not strong authentication.
- The HCE private key is non-exportable, but this POC does not require hardware-backed storage, Android key attestation, user authentication for each signature, malware resistance, or device-integrity checks.
- The local debug enrollment trusts the tester's out-of-band device selection. It does not bind a credential to an employee account.
- Replay resistance is limited to the reader's unpredictable in-memory challenge and current session.
- ECDSA verification authenticates possession of the registered private key, not the phone user or physical location.
- Allowing `6A82` to reach the legacy UID path preserves compatibility but retains the weaker UID security boundary. Once this AID is selected, the no-fallback rule prevents deliberate failure from downgrading that session.
- A malicious emulator that deliberately does not expose this AID can reach the legacy branch if it can also present a registered/cloned legacy UID. The POC cannot remove that inherent legacy compatibility risk.
- Screen, lock-state, and OEM HCE routing behavior can vary and must be checked on the intended physical phones.

## 10. Verification boundary

### 10.1 Unattended checks to complete before user-assisted tapping

- Build all modules and run JVM unit tests.
- Test exact SELECT and AUTH command byte encoding.
- Test the exact 12-byte SELECT command, 38-byte AUTH command, 74-byte signing input, and 26--90-byte successful response bounds.
- Test response parsing for valid and truncated data, DER lengths below 8 and above 72, malformed/non-canonical/trailing DER, and all listed/unknown status words.
- Test command validation priority for wrong CLA, INS, P1/P2, exact length/structure, SELECT AID, and readiness.
- Test decision logic for non-ISO-DEP UID, SELECT `6A82` fallback, SELECT success, SELECT transport failure, and non-`6A82` SELECT failure.
- Test that every failure after SELECT success remains `HCE_REJECTED` and cannot yield `PHYSICAL_UID`.
- Test signature success against a registered P-256 public key, plus wrong key, changed challenge, changed AID, changed credential ID, unknown credential ID, and reused response failures.
- Test card asynchronous signing with active generation, deactivation/cancellation, stale completion discard, one-pending-AUTH enforcement, and current-session `6F 00` handling.
- Test reader processing-guard, single-worker serialization, lifecycle cancellation, stale UI suppression, `IsoDep` closure, and explicit Reset behavior.
- Test both UI models' exact palette/content/ID formatting, and use controllable time to test the 9,999/10,000ms reset boundary, replacement, lifecycle/manual cancellation, deliberately late callbacks, reader atomic `resetIfCurrent`, and card UI/session separation.
- Validate the generated role-illustration provenance, PNG transparency/aspect,
  packaged debug/release parity, palette-edge composites, accessibility
  descriptions, and portrait READY layout as specified in sections 8.1 and 8.2.
- Build and install each APK on its assigned device through serial-specific ADB commands.
- Assert the merged manifests contain the required NFC/HCE declarations and that `EnrollmentActivity` exists only in the debug reader APK.
- Use serial-specific ADB to retrieve the exact card enrollment log, verify reader `SUCCESS`, idempotent success, `INVALID_BUNDLE`, `CREDENTIAL_ID_MISMATCH`, `ALREADY_ENROLLED`, `REPLACED`, `CLEARED`, and `NOT_ENROLLED` results, and restore the correct registration afterward.
- Use ADB and visible UI inspection to verify launch, package presence,
  foreground state, NFC feature/state, key creation, enrollment transfer, and
  non-secret diagnostic states.
- Exercise non-RF UI and parser error paths where deterministic debug/test entry points exist.

Unattended checks cannot prove RF discovery, OEM HCE routing, target positioning, target removal/debounce behavior, or physical-card UID delivery.

### 10.2 User-assisted physical checks required later

1. With the registered card phone awake and presented to the reader phone,
   SELECT and AUTH complete; the reader shows `HCE_AUTHENTICATED` with the same
   credential ID shown by the card app.
2. With an unregistered or signature-invalid HCE credential after successful
   SELECT, the reader shows visible `FAILED` with the concise post-SELECT HCE
   rejection/no-UID-fallback wording, retains internal `HCE_REJECTED` in logs,
   and never reports the Android random UID as a physical credential.
3. With a MIFARE Classic or Ultralight card presented to the reader, the reader
   shows `PHYSICAL_UID` and the same stable uppercase UID on repeated
   presentations.
4. Removing a target during either transceive produces an error/retry result without UID fallback; a later presentation starts a fresh challenge.
5. For both an authenticated HCE presentation and a MIFARE presentation,
   the terminal state is filmed in portrait with the role illustration, state,
   and large ID all readable and unobscured; the screen visibly returns to its
   ready state after approximately 10 seconds and a fresh re-presentation
   succeeds. This is tracked in T-009 and is not replaced by unattended READY
   inspection.

## 11. Acceptance criteria

The POC is accepted when:

- both APKs build and install on their assigned physical devices;
- all unattended checks in section 10.1 pass and their commands/results are recorded in the relevant tasks;
- all user-assisted checks in section 10.2 pass when the user is available;
- the same reader app demonstrates both the physical UID route and HCE authenticated route;
- HCE authentication uses only a previously registered public key, not a public key self-presented by the authentication response;
- no error after SELECT success reaches the UID result;
- no private key or other secret is committed to the repository or emitted in logs.
