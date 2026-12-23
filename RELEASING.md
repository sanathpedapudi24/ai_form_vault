# Releasing

Follow these steps in order. Do not create a release by pushing random tags.

## Checklist

1. Bump versions in `app/build.gradle.kts`:
   - increase `versionCode` by at least 1
   - set `versionName` to the release version (for tag `v4.3.1`, use `"4.3.1"`)
2. Run checks locally:

```powershell
.\gradlew.bat :app:testDebugUnitTest
.\gradlew.bat :app:lintDebug
.\gradlew.bat :app:assembleDebug
```

3. Commit and push `main`:

```powershell
git commit -am "release X.Y.Z"
git push origin main
```

4. Wait for the CI workflow to pass on `main`.
5. Create and push the tag as a separate command (do not rely on `--tags`):

```powershell
git tag -a vX.Y.Z -m "AI Form & Vault X.Y.Z"
git push origin vX.Y.Z
```

6. Verify the GitHub Release:
   - asset name matches `ai-form-vault-X.Y.Z.apk`
   - version name/tag match
   - `apksigner verify --print-certs` output matches the expected release certificate

## CI guards

The release workflow fails before signing/publishing when:

- the tag version does not match `versionName` in `app/build.gradle.kts`
- `versionCode` is not greater than the previous `v*` tag's `versionCode`

Keep the signing keystore and passwords out of the repo; releases require the configured GitHub secrets.
