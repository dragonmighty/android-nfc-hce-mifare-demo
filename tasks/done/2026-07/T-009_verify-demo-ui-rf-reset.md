# T-009 Verify demo UI over RF and automatic reset

Status: Completed

Depends on: T-006, T-008

Spec: `specs/hce-reader-poc.md`, especially sections 8.1 and 10.2

## Goal

Use user-assisted NFC presentations to verify that the new portrait demo UI
shows the correct terminal state and trustworthy large ID, returns to its
initial state after approximately 10 seconds, and accepts a fresh presentation.

## Scope

- Present the registered HCE card phone to the reader and observe both
  terminal screens, their IDs, colors, instructions, and automatic return.
- Present a physical MIFARE card to the reader and observe the physical UID result,
  color, instructions, automatic return, and a fresh second presentation.
- Record concise, redacted visual/RF evidence without committing credentials,
  enrollment bundles, or private material.
- Keep the existing T-006 authentication-failure/no-UID-fallback check separate
  unless the same test session can safely collect both sets of evidence.

## Acceptance criteria

- [x] HCE success shows green `AUTHENTICATED`/`HCE_AUTHENTICATED` screens and
  the same grouped credential ID on both devices.
- [x] The HCE terminal presentations return to `READY` about 10 seconds after
  render, and a fresh presentation authenticates with a fresh reader attempt.
- [x] MIFARE success shows green `PHYSICAL_UID` with the stable grouped UID and
  never displays it as an HCE credential.
- [x] The physical terminal presentation returns to the operational initial
  state about 10 seconds after render, and a fresh presentation is accepted.
- [x] Status, ID, color, removal/retry text, and layout are legible in the
  intended two-phone portrait video framing.
- [x] Evidence and results are recorded here with credential/UID values redacted.

## Verification

User-assisted RF evidence was collected read-only on 2026-07-25 from
the assigned card and reader devices; no app reset, relaunch, force-stop, or
other state mutation was performed.

- The reader retained four distinct `READING -> HCE_AUTHENTICATED -> READY` cycles.
  Each successful cycle used the same redacted, grouped registered credential
  ID. The terminal-to-ready deltas were 10.022 s, 10.028 s, 10.021 s, and
  10.025 s. Later `READING` entries prove fresh reader attempts were accepted
  after the resets.
- NFC stack evidence for the observed HCE attempts identified NFC-A ISO-DEP and
  two successful raw transceives per attempt: a 2-byte SELECT response followed
  by an 89-byte AUTH response. The reader then emitted
  `HCE_AUTHENTICATED`; it emitted no `PHYSICAL_UID`, `HCE_REJECTED`, `ERROR`,
  timeout, or `TagLostException` within those HCE cycles. Full challenges and
  signatures are intentionally not logged, so challenge-byte uniqueness cannot
  be inspected directly from runtime logs; the distinct accepted attempts use
  the per-attempt challenge path already covered by T-008's deterministic
  verification.
- The reader initially retained one separate MIFARE Classic NFC-A presentation. The NFC stack
  explicitly classified it as `Mifare Classic`; the app emitted
  `READING -> PHYSICAL_UID` with a redacted grouped UID and returned to `READY`
  after 10.025 s. No HCE result was emitted for that presentation.
- A follow-up user presentation then produced three additional distinct
  `READING -> PHYSICAL_UID -> READY` cycles with the same redacted grouped UID.
  Their terminal-to-ready deltas were 10.014 s, 10.024 s, and 10.026 s. This
  confirms stable physical identity, automatic return, and repeated fresh
  acceptance after reset; none entered the HCE route or emitted an error.
- No app crash, ANR, stale terminal republish, duplicate terminal result, or UID
  fallback was found in the retained session logs. Both app Activities and
  processes still existed, but both screens had slept by read-only inspection.
- The user directly observed the RF demo and reported that it appeared to work.
  This human terminal-screen observation is corroborated by the app's retained
  state transitions and the exact state/color/content mappings already verified
  in T-008. After the final physical reset, an awake reader screenshot and
  accessibility tree independently showed the unobscured realistic reader
  illustration, large `READY`, blue background, presentation instruction, and
  no stale result ID in the intended portrait framing. The card device's retained app-tag
  log did not preserve these recent card-side events, so no credential or
  private material was reconstructed or added to the repository.
