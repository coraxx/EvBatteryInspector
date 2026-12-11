# Notes for Claude

EV Battery Inspector: iOS (SwiftUI + CarPlay, `iOS/`) and Android (Kotlin + Compose, `Android/`)
apps that read EV high-voltage battery data through an ELM327/STN OBD adapter.

## Rules

- **Both platforms stay feature-equal.** A change on one side (vehicle profile, decoding, screen,
  file format) is mirrored on the other. When a pull request touches only one platform, port it
  in a follow-up pull request and link the two.
- **Vehicles are data.** Each platform is one `vehicles/<id>.vehicle.json` (format in
  `vehicles/README.md`), read by `DefinitionProfile` in `VehicleDefinition.swift` and
  `VehicleDefinition.kt`. Adding or fixing a car means editing JSON, not app code. Each step's
  `comment` says whether the value is confirmed on a real car; keep that current. Only Tesla
  (listen-only CAN) is still code: `TeslaProfile.swift` / `.kt`.
- **Both interpreters must stay identical.** A new key in the format is implemented in both
  files, documented in `vehicles/README.md`, and covered by a log.
- **Read only.** `ELMClient` whitelists reading services (`ELMClient.swift`, `ElmClient.kt`).
  Never widen it to writing, resetting or security-access services.
- **No tracking, no user data.** Using the network is fine; collecting data about users is not: no
  analytics, no crash reporting service, no account, no device identifiers, nothing sent unseen in
  the background. Whatever leaves the phone is shown to the user first and listed in `PRIVACY.md`.
  So far two things are sent. The car report (`ReportSender` in `Report.swift` / `Report.kt`): sent to report.evbi.coraxx.net only
  when the user taps Send after seeing the complete text. `ReportText` masks the VIN and drops
  identifying requests; keep that, and never add device data to a report. And the arrival
  forecast (`TripPlanner.swift` / `.kt`, opt-in): search, position and destination to Apple
  (iOS) or valhalla1.openstreetmap.de (Android), the points of up to three suggested routes to
  api.open-meteo.com, once per destination (and on "Try again") and again after leaving the route
  (then one route only); the location only while a destination is set
  (also in the background) or "Record position" (opt-in) records a drive. Recordings with positions
  are shared without them unless the user picks otherwise (`exportURL` / `exportFile`).
- **No personal data in the repository.** Logs under `Logs/` must go through
  `Tools/anonymize-logs.py` first (masks the last 6 characters of every VIN). Never commit full
  VINs, names, locations, Bluetooth addresses or Bluetooth captures (`.pklg`). Raw logs live outside
  the repository in `~/EvBatteryInspector-raw-logs`; `Tools/pull-logs.sh` fetches them from the
  iPhone there and writes only the anonymised copy into `Logs/`.
- **Sources.** Only use identifiers and scalings from a real car log or from sources whose licence
  allows it; record them in `NOTICE.md`. Do not mention or use data taken from closed commercial
  apps.
- **Strings** shown to users are short; longer explanations belong behind an info button.
  All app texts live in `i18n/strings.json` (give every language); run
  `python3 Tools/i18n/generate.py` after editing, never edit the generated `Localizable.xcstrings`,
  `L.swift`, `L.kt` or `values*/strings.xml` by hand. Units and numbers in SwiftUI use
  `Text(verbatim:)`; a plain `Text("mV")` makes Xcode add the string to the catalog on every build. Vehicle value names are in
  `vehicles/labels.json`. Log comments and CSV headers stay English.

## Testing

- `Tools/replay/run.sh` plays every log in `Logs/`, `Tools/replay/` and `vehicles/` through the vehicle files on
  macOS and compares with `Tools/replay/expected.jsonl`. After an intended change run
  `Tools/replay/run.sh expect` and review the diff of `expected.jsonl`. It also writes the car
  reports for `Tools/replay/report-fixture.json` and `report-fixture-other.json` ("Other car",
  engine `none`) and compares with `report-expected.md` and `report-expected-other.md`.
  It also finds the charges in the recordings (`Logs/Aufnahmen/` and the made-up ones in
  `Tools/replay/charge/`) and compares with `charge-expected.txt` (`ChargeAnalysis.swift` / `.kt`),
  and their distance, acceleration and climb with `drive-expected.txt` (`Recording.swift` / `.kt`).
  The arrival forecast for the made-up route `Tools/replay/forecast/route-fixture.json`, with every
  vehicle file's `massKg`, is compared with `forecast-expected.txt` (`ArrivalForecast.swift` / `.kt`).
  The positions in the made-up recording `Tools/replay/location/positions.jsonl`, and sharing it
  without them, are compared with `location-expected.txt` (`Recording.swift` / `.kt`).
  The battery check for the made-up cars in `Tools/replay/check/cases.json` is compared with
  `check-expected.txt` (`BatteryCheck.swift` / `.kt`).
- The vehicle badges at the top of `README.md` count the vehicle files by status; after adding a
  file or changing a status run `python3 Tools/readme-badges.py` (the replay check fails otherwise).
- `cd Android && ./gradlew testDebugUnitTest` checks that Android reads the same logs exactly like
  iOS (same `expected.jsonl`) and writes the same report text (same `report-expected.md`).

- Demo mode simulates every platform (`SimulatedTransport.swift` / `.kt`); vehicle files with
  `"demo": { "kind": "sample" }` answer from their sample log `vehicles/obd-log-<id>-sample.txt`
  (`SampleTransport.swift` / `.kt`). Sample logs are test data, never recordings of a real car.
- Real logs in `Logs/obd-log-*.txt` show every request and answer; recordings in
  `Logs/Aufnahmen/` are JSON lines (`.jsonl`, or raw-deflate compressed `.jsonl.zlib`).
- Releases: `RELEASING.md`. A tag `v<version>` builds the signed APK (GitHub Actions) and the
  TestFlight build (Xcode Cloud, `iOS/ci_scripts/`); versionName and MARKETING_VERSION must match it.
  Versions are year.month.number (`2026.12.0`, `2026.12.1`, `2027.1.0`); versionCode just counts up.
- iOS: `xcodebuild -project iOS/EVBatteryInspector.xcodeproj -scheme EVBatteryInspector
  -destination 'generic/platform=iOS Simulator' build`
- Android: `cd Android && ./gradlew assembleDebug`
