# Delivery workflow

After each completed set of changes, run the relevant checks, commit the changes,
push to GitHub, and create and push a new increasing version tag. Follow the
tag-triggered release build through completion and verify that its APK is
published. Keep the app's default version name and code consistent with the new
release. Do not release each intermediate edit separately.

This is the user's standing preference; no additional confirmation is needed
for these delivery steps. Never commit signing keys, credentials, or generated
build files.

On Windows, use `./tools/verify.ps1` for validation and invoke any additional
Gradle commands only through `./gradlew.ps1`; never call `gradlew.bat` directly.
The bootstrap rejects Java versions older than 17, discovers the repository JDK
or Android Studio JBR, and moves Gradle caches and build outputs to an isolated
path under `%LOCALAPPDATA%\DraftingRoom5` so OneDrive cannot lock generated
files. The canonical tiers and troubleshooting rules are in
`docs/VALIDATION.md` and must be followed by future sessions:

- `Fast` with explicit `-Tests` while implementing logic;
- `Changed` before routine commits, automatically scoping tests, lint, and
  assembly to affected modules and change types;
- `Commit` / `Release` for full unit-test, lint, and debug-assembly verification
  across all modules.

Use `-Scope App` or `-Scope All` to override automatic classification when
needed. Use `-PlanOnly` to inspect the selected checks without running them.

Do not routinely run `clean` and do not combine memory-heavy gates manually.
The verification script performs one bounded automatic retry for recognized
Windows locks or heap failures.

# UI copy

Never put part of a word in parentheses for pluralization (for example, avoid
`fix(es)` or `item(s)`). Use dynamic singular/plural wording or a natural
plural noun instead.

# Genealogy website parity

The read-only family genealogy website lives in `web/` and mirrors the Android
genealogy workspace in `app/src/main/java/dev/draftingroom5/genealogy/`.
Whenever genealogy data models, `.gdz`/GEDCOM tags, relationship or origin
algorithms, AI search/story prompts, or read-only UI screens change in the
Android app, update the matching `web/` implementation and tests in the same
change following `docs/GENEALOGY_WEB_PARITY.md`.

Before committing changes that touch `web/`, run inside `web/`:
- `npm run typecheck`
- `npm run build`
- `node --check server.js`
- `npm test`
- `npx eslint firestore.rules`

