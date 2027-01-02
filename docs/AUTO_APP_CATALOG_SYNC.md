# Automatic My App Store release catalogue synchronization

## Behaviour

- GitHub Actions runs every 10 minutes and can also be started manually.
- It reads every entry in `app-catalog.json`; there is no hard-coded application list.
- For each entry it checks the newest published GitHub Release (stable or prerelease) for the configured `assetName`.
- It reads the exact Android version metadata declared in the release body:
  - `Version-Code: <actual Android versionCode>`
  - optional `Package: <applicationId>`
- It updates `versionCode` and `versionName` only when the release is newer and the package marker is consistent.
- It never infers Android versionCode from the semantic-version suffix and never downgrades a listing.
- It commits catalog changes using this repository's scoped `GITHUB_TOKEN`; no cross-repository PAT or secret is required.

## Release contract for every catalogued app

Every APK publishing workflow must include the actual version metadata in the GitHub Release body, for example:

```yaml
body: |
  Version-Code: ${{ env.APP_VERSION_CODE }}
  Package: com.example.application
```

The configured release asset name must exactly match the entry's `assetName` in `app-catalog.json`. The package marker should match the catalog's `packageName`.

For apps whose versionCode is read from the APK rather than an environment variable, extract it from the successful `aapt dump badging` output before creating the Release and write that value as `Version-Code`.

## Adding another app

Add one object to `app-catalog.json` with its id, name, packageName, repository, assetName and current version metadata. Ensure that repository's release workflow publishes the expected asset and the release-body metadata above. The scheduled synchronizer automatically includes the new entry; no central workflow edit is needed.

## Diagnostics

Open Actions → **Sync all My App Store app versions**. The run log lists every updated application and explicitly warns when a release is missing metadata, has a package mismatch, or would downgrade the installed version mapping.
