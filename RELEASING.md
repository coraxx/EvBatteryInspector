# Releasing

Both apps are released together under one version number. Pushing a tag `v<version>` builds:

- **Android:** a signed APK published as a GitHub release
  (`.github/workflows/android-release.yml`, GitHub Actions).
- **iOS:** an archive uploaded to TestFlight (Xcode Cloud, checks in `iOS/ci_scripts/`).

## Version numbers

Calendar versions, like Home Assistant: **year.month.number**, the number counting the releases in
that month from 0. So `2026.12.0`, a second release in December `2026.12.1`, then `2027.1.0`.
No leading zeros (`2027.1.0`, not `2027.01.0`): the App Store reads each part as a number and only
accepts a version higher than the last one.

Android's `versionCode` is a separate counter that only goes up by one per release (32, 33, …);
users don't see it. The iOS build number is set by Xcode Cloud.

## A release

1. Raise the version, the same on both platforms:
   - Android, `Android/app/build.gradle.kts`: `versionName` (e.g. `2027.1.0`) and `versionCode`
     (+1; Android only installs an update with a higher one).
   - iOS, in Xcode under the target's General tab: Version (`MARKETING_VERSION`).
2. Run the checks (`Tools/replay/run.sh`, `cd Android && ./gradlew testDebugUnitTest`), commit and
   push to `main`.
3. Tag the commit and push the tag:

   ```bash
   git tag v2027.1.0
   git push origin v2027.1.0
   ```

4. Watch the run under Actions on GitHub and in App Store Connect under Xcode Cloud. Internal
   TestFlight testers get the build right away; external testers after Apple's beta review.
   For the public beta group, the texts for App Store Connect (test information, review notes)
   are in [docs/testflight.md](docs/testflight.md).

Both builds stop when the tag does not match the version in the app. To fix a wrong tag, delete it
(and the GitHub release, if one was published) and tag again:

```bash
git tag -d v2027.1.0
git push origin :refs/tags/v2027.1.0
gh release delete v2027.1.0 --yes
```

## One-time setup: Android release key

The key signs every APK on GitHub. **Keep it and its password safe** (password manager plus an
offline copy): without it no update can be installed over the existing app any more. It never goes
into the repository (`*.jks` is in `.gitignore`).

1. Create the key with the `keytool` that comes with Android Studio:

   ```bash
   "/Applications/Android Studio.app/Contents/jbr/Contents/Home/bin/keytool" -genkeypair -v -keystore ~/evbi-release.jks -alias evbi -keyalg RSA -keysize 4096 -validity 10000
   ```

2. In the repository on GitHub, Settings → Secrets and variables → Actions → New repository
   secret, add:

   | Secret | Value |
   |---|---|
   | `ANDROID_KEYSTORE_BASE64` | the key file as text: `base64 -i ~/evbi-release.jks \| pbcopy`, then paste |
   | `ANDROID_KEYSTORE_PASSWORD` | the password given to `keytool` |
   | `ANDROID_KEY_ALIAS` | `evbi` |
   | `ANDROID_KEY_PASSWORD` | the same password (`keytool` keeps one password for the file and the key) |

   Pull requests from forks get no access to these secrets.

3. The key's fingerprint is shown in the README (Installation), so users (and Obtainium or
   AppVerifier) can check that an APK is really from this project. With a new key, update it:

   ```bash
   "/Applications/Android Studio.app/Contents/jbr/Contents/Home/bin/keytool" -list -v -keystore ~/evbi-release.jks -alias evbi | grep SHA256
   ```

Should the app go to the Play Store later, choose to use this existing key for Play App Signing;
then updates from GitHub and from the Play Store fit each other.

## One-time setup: Xcode Cloud

1. Prepare Xcode:
   - Xcode → Settings → Accounts: signed in with the Apple ID of the developer team (Account
     Holder or Admin role).
   - Share the scheme, Xcode Cloud only sees shared schemes: Product → Scheme → Manage Schemes,
     tick **Shared** for EVBatteryInspector, then commit and push the new
     `iOS/EVBatteryInspector.xcodeproj/xcshareddata/` folder.
   - Then open the menu **Integrate → Create Workflow…** (Xcode 14 and later; older versions had it
     under Product → Xcode Cloud). The same is reachable in the Report navigator (⌘9) → **Cloud** →
     Get Started. Choose the product EV Battery Inspector. Xcode asks to give Xcode Cloud access to
     the GitHub repository; allow it for `coraxx/EvBatteryInspector`.
2. Set up the workflow (name e.g. "Release"):
   - **Start Conditions:** remove "Branch Changes", add **Tag Changes** for tags beginning with `v`.
     Only tags start a build, so the 25 compute hours a month included in the developer
     programme last for far more releases than needed.
   - **Environment:** latest release of Xcode and macOS.
   - **Actions:** Archive – iOS, deployment preparation **TestFlight (Internal Testing Only)** or
     **TestFlight and App Store**.
   - **Post-Actions:** TestFlight Internal Testing with your tester group; add TestFlight External
     Testing for a public beta group.
3. In App Store Connect → Apps → EV Battery Inspector → Xcode Cloud → Settings → **Build Number**,
   set the next build number above the last manual upload (that was 32, so 33).

Xcode Cloud signs with Apple's cloud certificates and the app's profile, including the CarPlay
entitlement of the App ID. Before archiving, `iOS/ci_scripts/ci_pre_xcodebuild.sh` checks that the
tag matches the version and runs `Tools/replay/run.sh`.
