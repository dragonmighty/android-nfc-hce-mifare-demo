# T-006 Verify HCE end to end

Status: Cancelled

Depends on: T-004, T-005

Spec: `specs/hce-reader-poc.md`

## Goal

Verify the approved HCE flow between the two physical Android devices.

## Outcome

The successful path was verified: SELECT, AUTH, registered credential lookup,
signature verification, and the `HCE_AUTHENTICATED` route completed without a
UID fallback, timeout, or tag-loss error.

The remaining forced-authentication-failure physical check was explicitly
cancelled by user decision during remote-publication preparation. It is not
claimed as completed verification.

## Recorded evidence

- The reader received an exact two-byte SELECT response followed by an 89-byte
  AUTH response and emitted `HCE_AUTHENTICATED Route: HCE signature`.
- The successful session contained no `PHYSICAL_UID`, UID fallback, exception,
  timeout, or `TagLostException`.
- Visible UI and ADB inspection confirmed both role activities remained in the
  foreground and the card UI displayed `AUTHENTICATED`.
- Physical MIFARE evidence is recorded separately in T-007.
