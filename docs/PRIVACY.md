# Privacy & data handling

This app stores some of the most sensitive personal data that exists
(Aadhaar, PAN, passport numbers) with no account, so what's encrypted and
what ever leaves the device matters more than usual. This is the honest,
specific answer, with the code that backs each claim.

## At rest, on the device

- **Vault metadata** is stored in Room backed by SQLCipher (`vault.db`). A
  random 256-bit database key is encrypted with AES-256-GCM and sealed by an
  Android Keystore key (`db.key`); the raw database key is passed to SQLCipher
  only while opening the database. The previous encrypted `vault.bin` format
  is retained only for one-time legacy migration (`vault.bin.migrated`). See
  `Store.kt` and `VaultDb.kt`.
- **Document page images** are re-encoded as JPEG and encrypted one by one
  with the same Keystore key (`img/<doc>_<page>.bin`). Nothing on disk is
  readable without the running app on this phone.
- **PIN**: a salted PBKDF2 hash is stored. After 5 wrong tries an
  escalating cooldown (30s, doubling, capped at 5 min) applies. The PIN gates
  the app UI and locked-vault Autofill; it is not the SQLCipher key and does
  not itself encrypt the database. See `Lock.kt` and `Services.kt`.
- **Android backup is off** (`allowBackup=false`, `no_backup.xml`): the
  Keystore key can't move to another phone, so a system backup copy would be
  unreadable anyway. Users back up with the app's own encrypted file instead.
- **Screenshots and screen recording are blocked** inside the app
  (`FLAG_SECURE`), which also hides it in the recent-apps preview.

## What leaves the device: nothing, unless you send it

There is no server, no account, no analytics and no cloud AI. Scanning (ML
Kit document scanner + text recognition), extraction, search, family
suggestions and Snap-to-Fill all run on the phone. The ML Kit models are
downloaded once by Google Play services; your images and text are not sent.

Things only leave when **you** do it: sharing a document page or a filled
form through the Android share sheet, or saving a backup file somewhere.
Shared copies are written to the app's cache and deleted the next time the
app starts.

## System-wide autofill: what other apps can see

Only when you pick AI Form & Vault as Android's autofill service **and** the
"Offer my details" switch is on. Password/credential inputs and ambiguous or
partial field matches are excluded. When a PIN is configured, the OS launches
a PIN prompt before profile values are returned; the service reloads current
facts after successful verification. The unlocked dataset is returned only
when the user accepts it. See `VaultAutofillService` and `AutofillAuthActivity`
in `Services.kt`.

**Offered:** name, date of birth, gender, father's, mother's and spouse's
names, mobile, email, address, PIN code, nationality, blood group, PAN.

**Never offered:** Aadhaar, passport, voter ID, driving licence and vehicle
numbers, roll numbers and expiry dates (`FactKey.shareable = false` in
`Model.kt`). Password and credential fields are excluded.

Details from family members' documents are never offered: autofill only uses
your own profile.

## Backups

Backup files (`.aivault`) contain vault metadata and images encrypted with
AES-256-GCM using a key derived from your passphrase (PBKDF2-SHA256, 210,000
iterations, random salt). Restore validates entry paths and page references;
it bounds the backup stream/total decompressed size to 512 MiB, metadata to 16 MiB
and each image to 32 MiB. Without the
passphrase nobody can open it, including the developer. A forgotten passphrase
can't be recovered.

## Deleting data

Deleting a document removes its database record before cleaning up its
encrypted image files. A cleanup failure may leave an unreferenced encrypted
file until app data is erased; it does not mean the document remains in the
vault. "Erase everything" deletes app files and the Keystore key. Flash
storage may retain physical blocks until the device reuses them.

## Regulatory note

This app has not been audited against India's Digital Personal Data
Protection Act or any other framework. Do that, plus a professional security
review, before handling real users' data at scale (PRD SEC-13).
