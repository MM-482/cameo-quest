# Cameo GitHub release checklist

The current release is **Cameo 0.4.5** (`versionCode 13`, package `dev.pov.tv`). Prepare one universal APK for `armeabi-v7a`, `arm64-v8a`, `x86` and `x86_64`. Preserve the existing sideload signing certificate for in-place updates. [Install](INSTALL_0.4.5.md) · [Release post](RELEASE_NOTES_0.4.5.md) · [Validation](AUDIT_0.4.5.md)

## Source and build

- Prepare the exact source set with `Get-CameoPublicSourceFiles` in a separate review checkout. Review its diff against the published base and inspect the staged index and ZIP contents. Keep the source tree and matching build inputs together.
- Keep the private handoff, build tools and caches, local machine configuration, signing keys, private device evidence, service credentials, account backups and installed account data out of the export. Public commit and tag metadata use the maintainer's approved GitHub no-reply identity.
- Review the README, release post, install guide, audit, notices and preview images for the final build. Use inspected renders with sample titles and artwork. Label generated concept images as concepts wherever they appear.
- Build the `distribution` variant with `assembleDistribution` from the reviewed inputs. Record source revision, package ID, version name and code, all four shipped ABIs, debuggable flag, compile/minimum/target Android SDKs, unit test counts and lint results. Record exact evidence for any physical-device claims and open issues.
- Check the December 5 anime and cast updates on the TV and mobile routes that use them. Review foldable navigation, in-place Continue Watching removal and source-specific photo credits in the exact build. Keep earlier development observations and universal candidate smoke tests distinct. [Release coverage](AUDIT_0.4.5.md)
- Verify the distribution APK with `apksigner verify --print-certs`. Compare its signing-certificate SHA-256 with the previous public APK and record the checked values in the audit. Keep keystore material off the source and release files.
- Retain `NOTICE.txt`, `GPL-3.0.txt`, `APACHE-2.0.txt`, `LibVLC-LICENSE.txt` and `FONT_NOTICES.md` in the APK. Pair the APK with its exact Android source and the pinned LibVLC 3.7.7 corresponding-source companion. [LibVLC provenance](LIBVLC.md)

## Package and verify

Run these from the reviewed build checkout in PowerShell. Set `$buildOutput` to the app build directory and `$companion` to the verified local LibVLC companion archive before running the packaging commands.

```powershell
.\scripts\test-public-source-policy.ps1
python scripts/verify-public-artifacts.py --self-test
.\scripts\package.ps1 -BuildType distribution -BuildOutput $buildOutput -LibVlcCompanion $companion
.\scripts\prepare-github.ps1 -BuildType distribution -BuildOutput $buildOutput
python scripts/verify-public-artifacts.py `
  --apk 'dist/Cameo-Android-0.4.5.apk' `
  --source 'dist/Cameo-Android-0.4.5-source.zip' `
  --report 'verification/public-artifact-audit.json'
```

- Confirm the staged APK and both ZIPs against the hashes and byte counts. Check archive integrity and the build/package metadata. The asset list consists of `Cameo-Android-0.4.5.apk`, `Cameo-Android-0.4.5-source.zip`, `Cameo-LibVLC-3.7.7-corresponding-sources.zip` and `SHA256SUMS.txt`.
- Review scanner findings and inspect every distributed image for account, device or library details. Record the static scan and visual checks separately. Keep private audit tooling output outside public exports.
- Compare the extracted application source ZIP with the source manifest and reviewed source tree. Rebuild and verify the packaged files after a change to application build inputs.
- Check every link and filename in the GitHub post. Version-specific links should point to `v0.4.5`. Keep earlier release claims scoped to their artifacts. [0.4.0 audit](AUDIT_0.4.0.md) · [0.3.0 audit](AUDIT_0.3.0.md) · [0.2.2 audit](AUDIT_0.2.2.md)

## Publish after approval

Present the reviewed post, source file inventory, exact asset hashes, privacy results and remaining validation limits. Use a separate publishing checkout based on the current remote history with only the reviewed source staged. Each commit, push, tag, draft, asset upload, publication and repository settings change has its own approval.

Use the approved publication branch, publisher name and GitHub no-reply address. Set `$releaseDirectory` to the reviewed release folder and `$releaseNotes` to the approved announcement. Review `git diff --cached` and reconcile the staged tree with the source manifest before committing.

```powershell
$repository = 'MM-482/cameo-android'
$tag = 'v0.4.5'
$title = 'Cameo 0.4.5 brings tvOS-inspired TV and iOS 27-inspired mobile designs'
$description = 'Cameo is an open-source Android media app for TVs, phones, and foldables, with tvOS- and iOS-inspired interfaces.'
$assets = @(
    'Cameo-Android-0.4.5.apk'
    'Cameo-Android-0.4.5-source.zip'
    'Cameo-LibVLC-3.7.7-corresponding-sources.zip'
    'SHA256SUMS.txt'
) | ForEach-Object { Join-Path $releaseDirectory $_ }

# Local commit and read-only author/committer verification
git -c "user.name=$publisherName" -c "user.email=$publisherNoReplyAddress" commit -m 'Release Cameo 0.4.5'
$reviewedCommit = git rev-parse HEAD
git show --no-patch --format=fuller $reviewedCommit

# Source push
git push origin "${reviewedCommit}:refs/heads/${approvedBranch}"

# Local tag and remote tag push
git -c "user.name=$publisherName" -c "user.email=$publisherNoReplyAddress" tag -a $tag $reviewedCommit -m $title
git push origin "refs/tags/$tag"

# GitHub draft, upload and publication
gh release create $tag --repo $repository --draft --verify-tag --title $title --notes-file $releaseNotes
gh release upload $tag @assets --repo $repository
gh release edit $tag --repo $repository --draft=false --latest

# Repository description
gh repo edit $repository --description $description
```

Before publishing, verify the draft points to the intended tag and contains the approved notes and four assets. After approval and publication, verify the landing page, versioned links and public downloads, compare the downloaded assets with the reviewed SHA-256 values and record the hosted CI result for the actual published revision. [Cameo repository](https://github.com/MM-482/cameo-android) · [GitHub CLI release commands](https://cli.github.com/manual/gh_release)
