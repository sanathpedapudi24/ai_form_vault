# AI Form & Vault

Native Android vault for Indian identity/family documents. Scan a document, confirm the extracted fields, then reuse the details for search, form filling, and on-device autofill. Nothing leaves the device: no `INTERNET` permission, no account, no analytics.

![CI](https://github.com/sanathpedapudi24/ai_form_vault/actions/workflows/ci-cd.yml/badge.svg)
[![Latest release](https://img.shields.io/github/v/release/sanathpedapudi24/ai_form_vault)](https://github.com/sanathpedapudi24/ai_form_vault/releases/latest)

## What it does

- Scan Aadhaar, PAN, voter ID, driving licence, passport, vehicle RC, marksheets, and bank passbooks with on-device ML Kit OCR.
- Review and confirm extracted facts before they are saved; manual corrections win over OCR.
- Keep documents encrypted at rest (Room metadata in SQLCipher, images AES-256-GCM, keys in Android Keystore).
- Search by name, number, relation, category, or expiry.
- Fill paper forms with SnapFill and supported app fields with the Android Autofill service.
- Export/import encrypted `.aivault` backups.

## Install

1. Download the latest signed APK from [Releases](https://github.com/sanathpedapudi24/ai_form_vault/releases/latest).
2. On Android, allow installs from unknown sources for the app you used to download/open the APK.
3. Install `ai-form-vault-<version>.apk` (Android 8.0 / API 26+).

Release signing certificate SHA-256 (verify before trusting a download):

```text
F4:62:58:40:79:8E:1E:9C:D1:D1:AE:14:BE:6B:FE:1D:70:E9:2C:BC:57:0D:75:E0:86:EC:8A:67:25:46:6B:90
```

## Build locally

Requirements: JDK 17, Android SDK Platform 36, Build-Tools 36.0.0.

```powershell
$env:JAVA_HOME = 'C:\path\to\jdk-17'
$env:ANDROID_HOME = 'C:\path\to\Android\Sdk'
.\gradlew.bat :app:testDebugUnitTest
.\gradlew.bat :app:lintDebug
.\gradlew.bat :app:assembleDebug
```

Debug APK output: `app/build/outputs/apk/debug/app-debug.apk`.

## How it works

The app is a single-module Kotlin + Jetpack Compose project. `Ocr.kt` reads text on-device, `Extractor.kt` turns it into typed facts, `VaultDb.kt`/`Store.kt` persist encrypted vault data, and `ui/` renders the review-first flows. See the [project wiki](https://github.com/sanathpedapudi24/ai_form_vault/wiki) for architecture, OCR, and roadmap details.

## Privacy

- No `android.permission.INTERNET` in the manifest.
- No account, no cloud sync, no analytics.
- Vault metadata is stored in SQLCipher; page images are encrypted with AES-256-GCM.
- Exported backups are passphrase-encrypted `.aivault` files.

Read more: [Privacy and Security](https://github.com/sanathpedapudi24/ai_form_vault/wiki/Privacy-and-Security) and [PRIVACY.md](docs/PRIVACY.md).

## Documentation

| Topic | Link |
| --- | --- |
| Wiki home | [Wiki](https://github.com/sanathpedapudi24/ai_form_vault/wiki) |
| Features | [Wiki: Features](https://github.com/sanathpedapudi24/ai_form_vault/wiki/Features) |
| Architecture | [Wiki: Architecture](https://github.com/sanathpedapudi24/ai_form_vault/wiki/Architecture) |
| OCR pipeline | [Wiki: OCR Pipeline](https://github.com/sanathpedapudi24/ai_form_vault/wiki/OCR-Pipeline) |
| Build and release | [CI_CD_SETUP.md](CI_CD_SETUP.md) |
| Release checklist | [RELEASING.md](RELEASING.md) |
| OCR evaluation | [OCR_EVALUATION_README.md](OCR_EVALUATION_README.md) |

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md).
