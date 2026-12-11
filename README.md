<p align="center">
  <img src="docs/logo.png" width="128" alt="EV Battery Inspector logo">
</p>

<h1 align="center">EV Battery Inspector</h1>

<p align="center">
  <a href="LICENSE"><img src="https://img.shields.io/badge/licence-MIT-blue" alt="MIT licence"></a>
  <img src="https://img.shields.io/badge/iOS-CarPlay-black?logo=apple" alt="iOS with CarPlay">
  <img src="https://img.shields.io/badge/Android-Compose-3DDC84?logo=android&logoColor=white" alt="Android">
  <a href="#supported-vehicles"><img src="https://img.shields.io/badge/tested%20on%20a%20car-1%20platform-brightgreen" alt="Vehicle files tested on a real car"></a>
  <a href="#supported-vehicles"><img src="https://img.shields.io/badge/untested-11%20platforms-yellow" alt="Vehicle files from community data, untested"></a>
  <a href="https://report.evbi.coraxx.net/health"><img src="https://img.shields.io/website?url=https%3A%2F%2Freport.evbi.coraxx.net%2Fhealth&label=report%20server&up_message=online&down_message=offline" alt="Report server status"></a>
  <a href="https://ko-fi.com/coraxx"><img src="https://img.shields.io/badge/Ko--fi-support%20the%20app-8B5E3C?logo=ko-fi&logoColor=white" alt="Support on Ko-fi"></a>
</p>

<p align="center">
  <a href="https://testflight.apple.com/join/HfKWPwHQ"><img src="https://img.shields.io/badge/iPhone-join%20the%20TestFlight%20beta-0D96F6?style=for-the-badge&logo=apple&logoColor=white" alt="Join the iPhone beta on TestFlight"></a>
  <a href="https://github.com/coraxx/EvBatteryInspector/releases/latest"><img src="https://img.shields.io/github/v/release/coraxx/EvBatteryInspector?style=for-the-badge&logo=android&logoColor=white&label=Android%20APK&color=3DDC84" alt="Download the latest Android APK"></a>
</p>

A free, open-source app for iPhone and Android that reads the high-voltage battery of an electric
car through an OBD-II adapter: every cell voltage, temperature sensor, state of health, capacity,
current and charge level, live and as recordings over time. Charges are found automatically, or
recorded from plugging in to unplugging with "Start charge", with the charging curve, a target and
a power alert; any charge can be laid over an earlier one. Cells that stay low or high over several
sessions are marked. Recordings show speed and acceleration next to the battery and, if you turn it
on, the altitude profile from the phone's barometer (no location).

- **Free, no ads, no account, no tracking.** The app collects no data. See [PRIVACY.md](PRIVACY.md).
- **Open source** under the [MIT licence](LICENSE).
- **iOS** (with CarPlay) in [`iOS/`](iOS), **Android** in [`Android/`](Android). Both apps
  share the same vehicle support, screens and file formats.
- **13 languages:** English, German, French, Spanish, Italian, Dutch, Norwegian, Swedish,
  Danish, Finnish, Polish, Portuguese and Czech.

<p align="center">
  <img src="docs/screenshots/ios-overview.png" width="160" alt="Overview with charge level, power and cell voltages">
  <img src="docs/screenshots/ios-cells.png" width="160" alt="All 100 cell voltages as a heatmap">
  <img src="docs/screenshots/ios-history.png" width="160" alt="Capacity and state of health over the distance driven">
  <img src="docs/screenshots/ios-recording.png" width="160" alt="A recording played back: state of charge and the altitude profile from the phone's barometer">
  <img src="docs/screenshots/ios-compare.png" width="160" alt="A charging curve laid over an earlier charge of the same car">
  <img src="docs/screenshots/ios-report.png" width="160" alt="Car report with the shortened VIN highlighted">
</p>

<p align="center"><sub>Demo mode on iPhone. The Android app has the same screens.</sub></p>

## Supported vehicles

| Platform | Models | Status |
|---|---|---|
| Stellantis Smart Car | Citroën ë-C3 / ë-C3 Aircross, Opel Frontera, Fiat Grande Panda | Tested on a real car |
| VW group MEB | VW ID.3/4/5/7/Buzz, Škoda Enyaq/Elroq, Cupra Born/Tavascan, Audi Q4 e-tron | From community data, untested |
| Stellantis e-CMP | Peugeot e-208/e-2008, Opel Corsa-e/Mokka-e, DS 3 E-Tense, Citroën ë-C4 | From community data, untested |
| Tesla | Model 3 / Y (needs an adapter cable for the centre console) | From community data, untested |
| Hyundai/Kia E-GMP | Hyundai Ioniq 5/6, Kia EV6/EV9, Genesis GV60 (own entry for 58/63 kWh) | From community data, untested |
| Hyundai Kona / Kia e-Niro | Kona Electric, e-Niro, e-Soul (39/64 kWh, 2018–2022) | From community data, untested |
| VW e-up! | VW e-up!, Seat Mii electric, Škoda Citigo e iV | From community data, untested |
| Renault Zoe ZE50 | Zoe from 2019 (52 kWh) | From community data, untested |
| MG4 | MG4 Electric (no SOC yet) | From community data, untested |
| BYD Atto 3 | BYD Atto 3 | From community data, untested |
| Jaguar I-Pace | Jaguar I-Pace | From community data, untested |
| Other car | Any car not in the list: connects to the adapter and lets you report the car | – |

**Your car is missing or shows wrong values?** That is exactly where help is needed: see
[Contributing](#contributing). You do not need to know how to program.

## Adapters

- **iPhone:** OBDLink MX+ (Bluetooth, MFi), Bluetooth LE adapters (OBDLink CX, Veepeak BLE,
  vLinker and similar), and Wi-Fi ELM327 adapters.
- **Android:** classic Bluetooth (OBDLink MX+, ELM327 clones), Bluetooth LE and Wi-Fi.

Cheap ELM327 clones often cannot handle the long multi-frame answers that cell voltages need.
An adapter with an STN chip (OBDLink) is the safe choice.

## Installation

- **iPhone:** join the public beta on TestFlight:
  [testflight.apple.com/join/HfKWPwHQ](https://testflight.apple.com/join/HfKWPwHQ). Install
  Apple's TestFlight app first, then open the link on the iPhone. The beta has room for 100 testers;
  the App Store release follows.
- **Android:** download `EVBatteryInspector-<version>.apk` from the
  [latest release](https://github.com/coraxx/EvBatteryInspector/releases/latest), open it on the
  phone and allow the installation from that source when Android asks. For an update, install the
  newer APK over the old one; your recordings stay. [Obtainium](https://github.com/ImranR98/Obtainium)
  can keep the app up to date with the repository address. Each APK comes with a `.sha256` file to
  check the download.

  Every APK from this project is signed with the same key. Its SHA-256 certificate fingerprint
  (for Obtainium, AppVerifier or `apksigner verify --print-certs`):

  ```
  87:A4:A3:1B:E8:1E:37:B2:2A:AF:05:86:24:16:90:03:18:1D:72:F1:B5:4F:50:62:41:98:20:74:EA:55:02:07
  ```

  If you installed an APK you built yourself or got from someone before, uninstall it once first:
  Android only accepts updates signed with the same key.

### Android Auto with the APK

Android Auto only shows apps from the Play Store unless you allow other sources once:

1. Open the Android Auto settings on the phone (Settings → Connected devices → Connection
   preferences → Android Auto, or search the settings for "Android Auto").
2. Scroll to the bottom and tap **Version** ten times, then confirm **OK** to allow developer
   settings.
3. Open the menu **⋮** at the top right → **Developer settings** and turn on **Unknown sources**.
4. Connect the phone to the car again. EV Battery Inspector now appears in the app list.

## Trying it without a car

Both apps have a demo mode that simulates each supported platform, so the screens can be used
and tested without an adapter. Vehicles without their own simulation answer from their sample log
(`vehicles/obd-log-<id>-sample.txt`).

## Building

- **iOS:** open `iOS/EVBatteryInspector.xcodeproj` in Xcode and run. Set your own team under
  Signing & Capabilities. The CarPlay entitlement only works with a team that Apple has granted it to;
  remove `CarPlay.entitlements` from the target to build without it.
- **Android:** open `Android/` in Android Studio and run, or see [Android/README.md](Android/README.md).
- **Releases:** a version tag builds both apps: a signed APK on GitHub and a TestFlight build
  through Xcode Cloud. See [RELEASING.md](RELEASING.md).

## Repository layout

| Folder | Content |
|---|---|
| `i18n/` | All app texts in every language; `Tools/i18n/generate.py` writes the iOS and Android files |
| `vehicles/` | One JSON file per vehicle platform, shared by both apps ([format](vehicles/README.md)) |
| `iOS/` | SwiftUI app with CarPlay |
| `Android/` | Kotlin / Jetpack Compose app |
| `Logs/` | Anonymised OBD logs and recordings from real cars and the demo mode, used for testing |
| `Server/` | The report server: turns car reports from the app into public issues, stores nothing |
| `Tools/` | Helper scripts: `anonymize-logs.py`, `replay/` (plays logs through the vehicle files), `i18n/` |
| `Design/` | App icon source |

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md). In short:

- **Car owners:** use Connection → "Report my car" in the app (if your car is not in the list,
  choose "Other car" first). It checks your adapter, reads the car
  once and shows you the complete anonymised report before anything is sent. Or
  [open an issue](https://github.com/coraxx/EvBatteryInspector/issues/new) with your car's make,
  model, year and battery size.
- **Developers:** pull requests for either platform are welcome. A change on one platform will
  be ported to the other.

## Support the project

The app is and stays free. The best support is a report for your car, a pull request or a star
on GitHub. If you would like to buy me a coffee: [ko-fi.com/coraxx](https://ko-fi.com/coraxx).

## Credits

Vehicle data for some platforms comes from other open projects. See [NOTICE.md](NOTICE.md).

Not affiliated with any vehicle or adapter maker. Reading diagnostic data is at your own risk;
the app only reads and never writes settings to the car.
