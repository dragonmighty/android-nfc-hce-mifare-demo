# T-008 Improve demo UI

Status: Completed

Depends on: T-004, T-005

Spec: `specs/hce-reader-poc.md`, especially sections 6--8

## Goal

Make both POC apps clear and attractive when filmed in portrait orientation,
while preserving the existing MIFARE UID route, HCE authentication security,
and small Android View implementation.

## Scope

- Add the specified single-screen visual hierarchy, large grouped ID, status,
  explanation, accessible blue/green/red state styling, spacing, rounded
  surfaces, typography, and restrained transitions to both apps.
- Keep the card's own credential ID prominent and show the reader's trustworthy
  result ID for physical UID and authenticated HCE outcomes.
- Map existing internal outcomes to the approved demo states without changing
  APDU parsing, signing, signature verification, enrollment, or UID routing.
- Automatically reset terminal presentations exactly 10,000 ms after render,
  with lifecycle/new-event cancellation and stale-callback protection.
- Preserve reader generation/challenge/resource invalidation on reset and keep
  the card visual timer independent of HCE session state.
- Add deterministic unattended tests and verify both variants. Install and
  inspect the READY screen on the intended devices when they remain reachable.
- Generate and display one realistic role illustration near the top of each
  screen: a physical card for the card app and an NFC reader for the reader
  app. Image-generation prompts must be recorded in JSON form.

## Out of scope

- Compose or another UI framework/design-system dependency.
- Menus, navigation, backend work, production enrollment, new persistence, or
  broad screen/device support.
- Target-removal detection or suppressing callbacks that Android reports after
  a continuously held target.
- Synthetic NFC/APDU debug entry points added solely to force terminal screens.
- Completing user-assisted RF/video acceptance in this implementation task.

## Acceptance criteria

- [x] Both apps have one modern portrait screen with large state text, short
  explanation, and an ID that is readable from a two-phone video framing.
- [x] IDs are uppercase hexadecimal, grouped left-to-right every four
  characters and wrapped at no more than three groups per line for display
  only; the card keeps its own credential ID visible whenever available and
  the reader never displays a stale result ID or Android random HCE UID.
- [x] Ready/in-progress, success, and failure use accessible blue, green, and
  red families and the specified exact palette respectively, with explicit
  text so color is not the only cue.
- [x] Native programmatic Views provide edge-to-edge/inset-safe scrollable
  layout, 38--42sp state, 30sp bold-monospace ID, 20--24dp rounded translucent
  surfaces, 300ms background transition, accessibility heading/live updates,
  and 48dp minimum control targets without adding a dependency.
- [x] Card display maps PREPARING/READY/AUTHENTICATING/AUTHENTICATED/FAILED as specified;
  reader display maps READY/READING/PHYSICAL_UID/HCE_AUTHENTICATED/FAILED and
  the physical-capable NO_CREDENTIAL state as specified.
- [x] PREPARING uses processing blue, displays `Preparing credential` and an em
  dash before ID generation, is distinct from RF AUTHENTICATING, and schedules
  no terminal reset.
- [x] Debug READY displays the exact complete enrollment bundle in a selectable,
  wrapped secondary card without competing with the primary ID; release never
  displays it.
- [x] The card reports AUTHENTICATING when asynchronous AUTH starts;
  deactivation from SELECTED/AUTHENTICATING becomes recoverable FAILED without
  overwriting an already terminal success/error presentation.
- [x] Card AUTHENTICATED/recoverable APDU FAILED displays return visually to
  READY exactly 10,000 ms after terminal presentation is accepted without mutating HCE
  security-session state; newer events and lifecycle teardown cancel
  generation-keyed stale visual resets. UNAVAILABLE/KEY_ERROR stays red.
- [x] Reader PHYSICAL_UID/HCE_AUTHENTICATED/FAILED displays return exactly
  10,000 ms after terminal presentation is accepted through atomic
  `resetIfCurrent(attempt)` at the next main-loop opportunity,
  which invalidates generation,
  challenge, worker/future, and `IsoDep`; newer events and lifecycle teardown
  cannot be overwritten by stale work or timers.
- [x] The reset epoch is not delayed by the 300ms color animation and applies
  only while the same presentation remains foreground/current.
- [x] UID fallback remains limited to no `IsoDep` or exact SELECT `6A82`, and a
  SELECT-success authentication failure still cannot fall back to UID.
- [x] Deterministic fake-scheduler tests cover display formatting/mapping,
  9,999/10,000ms boundaries, replacement/cancellation, forced old callbacks,
  manual/lifecycle/new-attempt races, and card UI/session separation without
  sleeping for ten wall-clock seconds.
- [x] Debug and release unit tests, lint, APK assembly, and `git diff --check`
  pass; results are recorded below.
- [x] Latest debug APKs install and launch on the card-role and reader-role devices
  when reachable, with portrait READY screens inspected and no app crash.
- [x] An independent sub-agent reviews the material UI/lifecycle changes and
  all actionable findings are resolved.
- [x] The card screen shows a generated realistic card illustration near the
  top, and the reader screen shows a generated realistic NFC-reader
  illustration near the top, without obscuring the large state or ID.
- [x] Both generated assets are appropriately sized Android resources, remain
  clear in portrait video framing, include useful accessibility descriptions,
  and their image-generation prompts are recorded as valid JSON.

## User-assisted follow-up

- Present the HCE card device and a MIFARE card to the reader device, then observe the terminal
  state, large ID, color/text result, 10,000ms return, and a
  successful fresh re-presentation in portrait video framing.
- Record HCE RF evidence in T-006 and any additional physical-card UI evidence
  as a follow-up note; prior T-007 protocol-route evidence remains complete.

## Verification

Completed unattended implementation verification on 2026-07-25, including the
subsequently added generated role-illustration requirement.

- Card implementation: native single-screen demo UI, retained own credential
  ID, debug-only selectable enrollment bundle, presentation-generation timer,
  and HCE event/concurrency handling. An independent review found and the
  author resolved deactivation/event races, NFC recovery, bundle ordering,
  system-bar ordering, interrupted color animation, and NFC-disabled retained
  ID behavior.
- Reader implementation: native single-screen demo UI, trustworthy-result-only
  ID rendering, atomic `resetIfCurrent`, challenge zeroing, resource closure,
  lifecycle cancellation, and cutout-safe insets. Independent review found no
  remaining actionable issue after fixes.
- Deterministic unit verification covers the 9,999/10,000 ms boundary, timer
  replacement/cancellation, deliberately stale callbacks, lifecycle/manual/new
  attempt races, reader resource invalidation, and a real pending card AUTH
  completing after the UI-only reset.
- Final clean command after hero integration: `./gradlew clean build
  --rerun-tasks` completed all 289 tasks successfully. Protocol debug/release
  each ran 15 tests, card each ran 33, and reader each ran 25; all 146 variant
  executions passed with no
  failures, errors, or skips. Debug and release APKs were assembled.
- Lint reported zero errors. Each app retains two non-blocking advisory warnings
  (`MissingApplicationIcon` and `UnnecessaryRequiredFeature`); reader compilation
  also reports deprecated system-bar API warnings for its legacy compatibility
  path.
- `git diff --check` exited successfully, but the repository has no commits and
  all 60 files are untracked, so a supplemental scan checked all relevant text
  files for trailing whitespace, conflict markers, and missing final newlines;
  it found none. Secret scans found no real enrollment bundle, credential,
  private key, pairing code, or token. No Compose, DI, database, network,
  navigation, or backend dependency was introduced.
- Latest debug APKs were installed with data preservation on the card-role and
  reader-role devices. An initial card-device-only
  `decorView` startup crash was found, fixed, independently reviewed, and
  retested. Both intended activities then remained foreground with no current
  crash entry.
- The card device showed portrait `READY` on exact `#0B3A67`, a prominent grouped own ID
  over three lines, and the complete selectable debug bundle. The reader device showed
  portrait enrolled `READY`, the presentation prompt, and `NO VERIFIED ID`
  without stale/random ID. The preserved reader enrollment matched the current
  card credential without clearing or replacement. NFC was enabled/unlocked;
  HCE AID routing and Reader Mode were active.
- Visible UI inspection confirmed the card READY screen. Reader inspection used
  ADB. Screenshots and UI trees
  were kept only in a temporary directory outside the repository, with report
  output redacted.

Generated role-illustration evidence:

- The image-generation skill, its prompting references, samples, and chroma
  helper instructions were read before generation. Exactly two provenance
  files were saved: `assets/imagegen/card-role.json` and
  `assets/imagegen/reader-role.json`. Each contains only one nonempty `prompt`;
  its exact `JSON.stringify` serialization was passed as the complete prompt
  to its own separate built-in new-image call. No combined generation or
  follow-up generation was needed.
- Chroma sources are retained under `assets/imagegen/source/`. The skill helper
  produced `card_role_hero.png` and `reader_role_hero.png` in their respective
  `drawable-nodpi` directories. Both finals are 1536x1024 RGBA, have transparent
  borders/corners, meaningful padding and antialiased edges, and contain no
  visible chroma fringe, text, logo, watermark, or extra object. Card visible
  coverage is 33.112%; reader coverage is 24.824%.
- Independent asset and integration reviewers approved the two single-object
  illustrations and their composites on the exact blue, green, and red state
  palettes. Debug and release APK resource tables map the logical drawables;
  decoded packaged pixels are identical to the source finals even where release
  resource optimization shortens filenames.
- Each app renders exactly one platform `ImageView` near the top of the existing
  inset-safe `ScrollView`, before the state and ID: `CENTER_INSIDE`,
  `adjustViewBounds`, maximum 280x176dp, and exact descriptions
  `Contactless smart card` / `NFC card reader`. No runtime loader, network call,
  or new dependency was added.
- Latest hero APKs were installed with data preservation. Both devices stayed
  foreground with no current crash, NFC/routing remained active, and enrollment
  remained matched. UI trees exposed exactly one correctly described image per
  app. Portrait screenshots showed clean transparent composition on
  `#0B3A67`, no crop/overlap, and retained prominent READY, ID, bundle/prompt,
  and Reset content. Visible UI inspection and role-targeted ADB verified both devices.

User-assisted RF/video observation remains outside this implementation task and
is tracked by `T-009_verify-demo-ui-rf-reset.md`. Existing HCE protocol follow-up
remains in T-006; prior physical UID route verification in T-007 remains
complete.
