# Contributing

## Project layout

- `app/src/main/java/com/aiformvault/` — app code.
- `Ocr.kt` — on-device ML Kit OCR and PDF/image helpers.
- `Extractor.kt` — rule-based extraction/normalization from OCR text.
- `Store.kt` / `VaultDb.kt` — encrypted persistence (SQLCipher Room DB + encrypted image files/backup).
- `ui/` — Jetpack Compose screens and shared UI components.
- `app/src/test/java/com/aiformvault/` — pure JVM unit tests.

## Environment

- JDK 17
- Android SDK Platform 36 and Build-Tools 36.0.0
- No `local.properties` is committed; set `ANDROID_HOME`/SDK path locally.

```powershell
$env:JAVA_HOME = 'C:\path\to\jdk-17'
$env:ANDROID_HOME = 'C:\path\to\Android\Sdk'
```

## Before opening a PR

Run the same checks CI runs:

```powershell
.\gradlew.bat :app:testDebugUnitTest
.\gradlew.bat :app:lintDebug
.\gradlew.bat :app:assembleDebug
```

## Tests

- Unit tests are pure JVM (no emulator, no Robolectric).
- Put logic that can be isolated from Android into plain Kotlin objects/files and test it there.
- New extraction or matching behavior needs a test in `ExtractorTest`, `MatchingTest`, `FeedbackTest`, or the closest focused test file.

## Commit style

Use short, scoped messages like:

- `fix(ci): ...`
- `docs: ...`
- `release: ...`
- `ui: ...`

## Security and privacy

- Never commit `release-keystore.jks`, `release-keystore-credentials.txt`, or other secrets/keys.
- Never attach real identity documents (Aadhaar/PAN/passport/etc.) to issues or PRs.
- The app has no network permission; do not add networked behavior without an explicit privacy review.

## More context

- [README](README.md)
- [CI/CD setup](CI_CD_SETUP.md)
- [Releasing](RELEASING.md)
- [Wiki](https://github.com/sanathpedapudi24/ai_form_vault/wiki)
