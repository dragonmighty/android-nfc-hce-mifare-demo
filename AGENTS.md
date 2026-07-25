# Repository Working Agreement

## Development approach

This repository uses specification-driven development (SDD).

1. Read `plan.md`, the relevant file in `specs/`, and the active task before making changes.
2. Define or update observable behavior in a spec before implementing it.
3. Work only from a task in `tasks/active/`.
4. Keep the implementation to the smallest change that satisfies the active task and its acceptance criteria.
5. Record verification results in the task before moving it to `tasks/done/YYYY-MM/`.

## Agent orchestration

- Use sub-agents when parallel work or a clearly bounded specialist task will
  materially reduce delivery time. Direct work by the main agent is also valid.
- Do not create a separate reviewer agent by default. Prefer focused automated
  checks and direct verification by the task owner.
- Add independent review only when the user requests it or when an active task
  explicitly identifies an unusually high-risk protocol, security, or
  concurrency change that needs it.
- When multiple agents are used, give each one non-overlapping file ownership
  and a single active-task owner. Dependent work starts only after the upstream
  artifact is ready.
- Every working agent reads this file, `plan.md`, the relevant spec, and the
  active task before making changes, then records verification in the task.

## Task management

- Task filenames use `T-000_task-name.md` with a permanent, zero-padded number and a lowercase kebab-case name.
- Never reuse a task number.
- New work starts in `tasks/backlog/`.
- Move a task to `tasks/active/` when work begins. Keep only the work currently being executed there.
- Move completed tasks to `tasks/done/YYYY-MM/` after all acceptance criteria pass.
- If requirements change, update the spec and task before changing code.

## POC and YAGNI rules

- This is a proof of concept. Prefer direct, readable code over reusable frameworks.
- Do not add a backend, dependency-injection framework, database, generalized NFC abstraction, or production enrollment flow unless a spec and active task require it.
- The shared `protocol` module contains only data and behavior that both apps need now.
- Do not implement speculative compatibility or future device support.

## Android verification

- The intended initial roles are one Android HCE card device and one Android
  NFC reader device.
- Use ADB for builds, APK installation, logs, shell inspection, and deterministic device targeting.
- Verify NFC behavior on the two physical devices; emulator-only evidence is insufficient.
- Serialize ADB and NFC interactions that could interfere with the same
  physical-device test session.
- Never store pairing codes, device PINs, tokens, private keys, or other secrets in this repository.

## Completion standard

A task is complete only when its acceptance criteria pass, relevant checks have been run, and the result is recorded in the task file. A successful build alone is not sufficient for tasks whose spec requires physical NFC behavior.
