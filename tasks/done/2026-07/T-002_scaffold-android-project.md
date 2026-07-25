# T-002 Scaffold Android project

Status: Done

Depends on: T-001

## Goal

Create the smallest buildable Gradle project containing `card-app`, `reader-app`, and `protocol` modules.

## Acceptance criteria

- [x] All three modules build from the command line.
- [x] Application IDs and minimum/target SDK choices are documented.
- [x] No NFC behavior beyond compile-time scaffolding is implemented.
- [x] No unused framework or dependency is introduced.

## Build choices

- Card application ID: `com.example.nfcpoc.card`
- Reader application ID: `com.example.nfcpoc.reader`
- Compile SDK: 35 (installed local platform)
- Target SDK: 35
- Minimum SDK: 28 (sufficient for this two-device POC without speculative legacy support)
- Build JDK: 21; Android bytecode/JVM target: 17
- Build tooling: Gradle Wrapper 8.9, Android Gradle Plugin 8.7.3, Kotlin 2.0.21

## Verification

Independent verification after review fixes:

- `java -version` reported OpenJDK 21.0.11 and `./gradlew --version` reported Gradle 8.9.
- `./gradlew clean build` succeeded: 248 actionable tasks; debug and release build, lint, checks, and unit-test tasks completed for all three modules.
- `./gradlew projects` listed exactly `:card-app`, `:reader-app`, and `:protocol`.
- Android SDK 35 `aapt dump badging` confirmed the two application IDs, compile/target SDK 35, minimum SDK 28, and each launcher activity.
- Debug and release APKs were produced for both apps; debug and release AARs were produced for `protocol`.
- Merged debug/release manifest inspection found no NFC permission, NFC feature, service, HCE action, or `BIND_NFC_SERVICE` declaration.
- Source inspection found only the two minimal launcher activities and no NFC APIs or behavior.
- `git diff --check` succeeded. Because the initial workspace is untracked, every generated text source was also checked with `git diff --no-index --check` after line-ending normalization.
- No physical-device verification was required because this task deliberately contains no NFC behavior.

## Review

- Independent review found that `plan.md` needed completion-state synchronization and that the empty `protocol` module was wired as an unused app dependency.
- The app-to-`protocol` dependencies and unused AndroidX flag were removed; T-003 will wire the module when it provides shared code.
- Re-review ran `./gradlew assembleDebug lintDebug` successfully and reported no remaining material findings. Missing application icons were accepted as non-blocking for this UI-excluded POC scaffold.
