# T-007 Verify physical-card UID

Status: Completed

Depends on: T-005

Spec: `specs/hce-reader-poc.md`

## Goal

Verify that the reader app obtains and displays the UID of the intended physical MIFARE card without entering the HCE authentication path.

## Acceptance criteria

- [x] The reader-role device detects the physical MIFARE card.
- [x] The reader displays a stable UID across repeated taps of the same card.
- [x] The result is labeled as the legacy UID authentication method.
- [x] HCE-only failures are not reported for a non-ISO-DEP card.
- [x] Relevant ADB logs and visible UI outcomes are summarized in this task.
- [x] Visible UI and ADB evidence are recorded.

## Verification

- During the user-assisted physical-card presentation, reader logcat recorded three `PHYSICAL_UID` results. All three carried the same UID, demonstrating stable repeated reads of one target; the UID value itself is intentionally omitted from this repository.
- The user subsequently confirmed that this target was the MIFARE physical card they had just presented. This resolves the target-identity uncertainty previously retained in T-006.
- Each observed result used the `LEGACY_UID` route. The corresponding session contained no HCE authentication rejection or other HCE-only failure.
- Read-only UI inspection showed the reader Activity in the foreground with the physical-UID result visible. ADB logcat independently supplied the repeated route evidence above.
