# Validation workflow

Use `tools/verify.ps1` for routine and release validation on Windows. It provides
path-aware routine validation plus full cross-module commit/release gates.

## Tiers

```powershell
# During implementation: pass one or more directly affected JVM test patterns.
./tools/verify.ps1 -Tier Fast -Tests 'dev.draftingroom5.retirement.ForecastCoordinatorTest'

# Before routine commits: inspect the working-tree diff and run affected checks.
./tools/verify.ps1 -Tier Changed

# Preview automatic classification without running Gradle.
./tools/verify.ps1 -Tier Changed -PlanOnly

# Override classification when the intended scope is known.
./tools/verify.ps1 -Tier Changed -Scope Wear

# Full unit test, lint, and debug assembly verification across all modules.
./tools/verify.ps1 -Tier Commit
```

`Fast` runs `git diff --check` and the requested unit-test filters. Without
`-Tests`, it intentionally runs the complete unit suite rather than guessing an
unsafe subset.

`Changed` reads tracked, staged, and untracked working-tree paths. It validates
PowerShell and XML syntax, scopes Gradle work to `app`, `wear`, `face`, or all,
and skips unit tests for resource-only or version-only Gradle edits.

`Commit` (and `Release`) runs the complete unit suite, lint, and APK assembly as
separate Gradle invocations so D8, lint, and tests do not compete for heap. Every
tier prints per-phase timings so future regressions are visible.

## Choosing the smallest safe tier

- Documentation, workflow, and validation-script edits: `Changed` performs
  whitespace and syntax checks without starting Gradle.
- Module-local Kotlin logic or UI: `Changed` runs that module's tests, lint, and
  APK assembly.
- Watch Face Format files in `face/`: `Changed` runs face lint and APK
  assembly. Validate `face/src/main/res/raw/watchface.xml` with Google's
  `wff-validator.jar` version 1 before tagging; the release workflow repeats
  that schema check. The face is a separate code-free package.
- Shared protocol, root Gradle, or cross-module changes: use `Commit`, or
  `Changed -Scope All` during iteration.

## Saved-data compatibility gate

Every released app-document schema must have an immutable serialized fixture under
`app/src/test/resources/compatibility/`. `ReleasedDocumentCompatibilityTest` must
decode every fixture, validate the complete domain object, and re-encode it into
the current explicit schema version. Schema-changing work must add a new fixture
and upgrader before release; it must not rewrite or remove older fixtures merely
to make the current codec pass. Unknown future versions and mixed-schema payloads
must continue to fail closed. The same fixtures cover documents embedded in local
recovery backups, and repository tests must prove that an upgrade is written
atomically only after successful decoding and validation.

## Stable Windows build state

`gradlew.ps1` derives a key from the checkout path and places generated state at
`%LOCALAPPDATA%\DraftingRoom5`:

- `gradle-user-home` contains downloaded Gradle dependencies;
- `android-user-home` contains Android tooling state;
- `repositories/<key>/project-cache` replaces the checkout's `.gradle` cache;
- `repositories/<key>/build` replaces `build` and `app/build`.

This keeps high-churn generated files outside OneDrive while leaving source in
the repository. Linux/macOS and GitHub Actions retain their normal in-repository
build paths because they do not set `DR5_BUILD_ROOT`.

The checked-in Gradle defaults use a 3 GiB heap, at most two workers, in-process
Kotlin compilation, no VFS watcher, and build/config caching. The verification
script additionally runs memory-heavy gates sequentially. If it recognizes a
transient Windows lock or Java/native heap failure, it stops Gradle and retries
that one gate once with a single worker. A second failure is reported rather than
hidden.

Do not run `clean` as routine validation. The isolated output is safe to reuse,
and incremental builds are materially faster. Use `./gradlew.ps1 --stop` only
for a confirmed stuck external process; the verification script handles known
recoverable cases itself.
