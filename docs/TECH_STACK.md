# Tech Stack — offline Android MVP

AI Form & Vault is a native Android app. The shipped product has no account,
backend, cloud AI, analytics or `INTERNET` permission.

| Concern | Choice |
|---|---|
| Language / UI | Kotlin, Jetpack Compose, Material 3 components and the app's green design system |
| Capture | ML Kit Document Scanner (edge detection, crop, quality guidance) and Android document/file pickers |
| OCR | ML Kit Text Recognition v2, on-device via Play services (Latin) with a limited Devanagari names/relatives fallback. Adaptive pipeline applies EXIF orientation, plain OCR, contrast, Otsu binarization and rotations when structural extraction is weak. OCR output remains a user-confirmed suggestion. |
| Extraction / classification | On-device Kotlin rules for Aadhaar, PAN, voter ID, driving licence, passport, vehicle RC, marksheets and bank passbooks; no cloud AI |
| Database | Room metadata backed by SQLCipher. A random 256-bit DB key is sealed by Android Keystore; `vault.bin` is legacy migration input only. |
| Page images | Re-encoded JPEG files encrypted individually with AES-256-GCM and an Android Keystore key; staged before replacing existing pages |
| Search | In-memory keyword and rule-based matching (`Matching.kt`) |
| Access | No account. Optional local PIN with salted PBKDF2 hash and optional biometric prompt; the PIN is an app/autofill gate, not the database encryption key. |
| Autofill | Native Android `AutofillService`; shareable facts only, credential/password fields excluded, local PIN confirmation required when configured |
| Reminders | WorkManager daily check with local notifications at expiry thresholds; OS scheduling is best-effort |
| Backup | Passphrase-encrypted `.aivault` archive (PBKDF2-HMAC-SHA256 + AES-256-GCM) through Android's file picker; restore validates IDs, entries and required pages and has a 512 MiB decompressed-content limit |

## Deliberately deferred

- Accounts, backend, cloud sync and server-side AI (future phase; no network permission today).
- Semantic/vector search.
- DigiLocker integration and Play Billing.
- PDF SnapFill and broad non-English OCR beyond the limited Devanagari name fallback.
- Fact-level extraction confidence/provenance scoring.
- Browser extension and cross-platform clients.
