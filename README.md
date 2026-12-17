# ArnelKape Staff (Android)

Android app for ArnelKape staff: owner, admin and cashier. It opens the staff console at
<https://ak.rgbpos.com/staff> in a secure in-app browser. It adds camera access for scanning member QR codes, and it updates itself.

- Every screen comes from the server, so web changes reach the app right away. Only changes to the app itself need a new release.
- Navigation stays on `ak.rgbpos.com`. Other links open in the phone's browser.
- No third-party libraries, only the Android SDK and Kotlin.

## Install

Download the latest APK on the phone:
<https://github.com/buscatoriogreg/arnelkape-staff-android/releases/latest/download/ArnelKape-Staff.apk>
(or open <https://ak.rgbpos.com/staff/app>), then allow "Install unknown apps" for the browser when Android asks.

## Self-update

- **When it checks:** at launch and at most every 4 hours. A manual check is in the console footer under "Check for updates".
- **Where it looks:** the latest GitHub Release. The release tag `v1.2.3` becomes versionCode `10203`, the same formula as `app/build.gradle.kts`.
- **How it installs:** the APK is downloaded, checked against the SHA-256 that GitHub publishes, and installed through Android's PackageInstaller.
- **First update:** Android asks once to allow "Install unknown apps" for ArnelKape Staff.
- **Signing:** Android only accepts an update signed with the same key.

## Releasing a new version

```bash
git commit -am "Describe the change (this message becomes the release notes)"
git tag v1.0.1
git push origin main --tags
```

GitHub Actions builds the signed APK, checks that it carries the release certificate, and publishes the release. Phones get it on their next check.

## Signing key

- **Location:** `/root/android-keys/arnelkape-staff/` on the server, with `release.jks` and `key.properties`. It is never committed.
- **CI copy:** the repository secrets `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS` and `KEY_PASSWORD`.
- **Certificate SHA-256:** `b700bd41a0b40e5e883705d04eb038f244bd514eeef6fad610bb2cd856d01b4d`.

**Back up that folder.** Without the key, no future version can update installed phones. Each phone would have to uninstall the app and install it again.

## Local build

Needs the Android SDK and JDK 17:

```bash
cp /root/android-keys/arnelkape-staff/key.properties .   # optional; otherwise debug-signed
./gradlew assembleRelease -PappVersionName=1.0.0
```
