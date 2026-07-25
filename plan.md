# NFC HCE POC Plan

## Objective

Validate one NFC flow that supports both legacy physical-card UID reading and an Android HCE card using an application-specific AID and APDU exchange.

## Current status

- SDD workspace initialized.
- Two Android devices are available through ADB.
- POC specification accepted and T-001 completed.
- Minimal Android project scaffold completed with `card-app`, `reader-app`, and `protocol` modules.
- Shared APDU encoding, parsing, enrollment validation, and reader routing decisions completed in `protocol`.
- HCE card and NFC reader applications are implemented and installed/launch-verified on their assigned Android devices.
- All unattended build, parser, enrollment, persistence, feature, foreground,
  crash, AID-registration, and Reader Mode checks are complete. The reader is
  left registered to the HCE card credential.
- A user-assisted card-to-reader presentation completed SELECT, AUTH,
  registered-key signature verification, and the HCE-authenticated route. The
  optional forced-failure follow-up was cancelled by user decision in T-006.
- A user-assisted MIFARE presentation produced stable `PHYSICAL_UID` results
  through the `LEGACY_UID` route, with visible UI and ADB evidence. T-007 is
  complete.
- T-008 completed both single-screen demo UIs with large IDs, exact
  status-dependent blue/green/red presentation, and generation-safe automatic
  return 10 seconds after terminal render. Clean debug/release verification and
  READY-screen inspection passed on both devices after resolving one
  device-specific inset startup crash. Separately generated realistic card and
  reader hero illustrations are packaged near the top of their respective
  screens with accessible descriptions; asset, APK, integration, and physical
  READY-screen verification passed.
- User-assisted RF/video observation of HCE and MIFARE terminal screens,
  10-second return, and fresh re-presentation completed in T-009.

## Milestones

1. Define the POC behavior and APDU contract.
2. Scaffold the smallest buildable Android multi-module project.
3. Implement the shared protocol and HCE card app.
4. Implement the reader app with UID/HCE branching.
5. Verify Android-to-Android HCE communication.
6. Verify physical MIFARE UID reading.

## POC boundaries

Included:

- One HCE card app.
- One NFC reader app.
- One small shared protocol module.
- Physical-device verification with one card-role Android device and one
  reader-role Android device.
- UID fallback only when the HCE AID was not selected.

Not included unless separately specified:

- Production backend or employee database.
- Production credential enrollment and revocation.
- App-store release work or a generalized design system.
- RC-S380 host integration.
- General support for arbitrary NFC readers or card families.

## Task index

- Done:
  - `tasks/done/2026-07/T-000_initialize-sdd-workspace.md`
  - `tasks/done/2026-07/T-001_define-poc-spec.md`
  - `tasks/done/2026-07/T-002_scaffold-android-project.md`
  - `tasks/done/2026-07/T-003_implement-shared-apdu-protocol.md`
  - `tasks/done/2026-07/T-004_implement-hce-card-app.md`
  - `tasks/done/2026-07/T-005_implement-nfc-reader-app.md`
  - `tasks/done/2026-07/T-006_verify-hce-end-to-end.md` (cancelled follow-up)
  - `tasks/done/2026-07/T-007_verify-physical-card-uid.md`
  - `tasks/done/2026-07/T-008_improve-demo-ui.md`
  - `tasks/done/2026-07/T-009_verify-demo-ui-rf-reset.md`
- Active: none
- Backlog: none
