# Contributing

Thanks for helping! There are two ways to contribute, and the first one needs no programming.

## 1. Report your car (no programming needed)

The most valuable help is data from cars the app does not support yet, or where values look wrong.

**In the app:** Connection → "Report my car". If your car is not in the list, choose "Other car".
Connect to your car, enter make, model and year, and
tap "Create report". The app checks your adapter, reads the car once and shows you the complete
anonymised report. Send it, or share it and attach it to an issue. See [PRIVACY.md](PRIVACY.md)
for what it contains and what never leaves your phone.

**Or by hand:** [open an issue](https://github.com/coraxx/EvBatteryInspector/issues/new) and include:

- make, model, model year, battery size (kWh) and battery type if you know it (LFP or NMC)
- your OBD adapter (brand and model)
- what you did and what you expected, with screenshots if helpful
- optionally the OBD log the app writes. **Before attaching a log, anonymise it** with
  `python3 Tools/anonymize-logs.py <folder-with-logs> <output-folder>`. That shortens the
  vehicle identification number to its first 11 characters. Do not post the full VIN.

## 2. Translations

The apps are available in English, German, French, Spanish, Italian, Dutch, Norwegian, Swedish,
Danish, Finnish, Polish, Portuguese and Czech. Corrections and new languages are welcome, and they
need no Swift or Kotlin either:

- All app texts are in [`i18n/strings.json`](i18n/strings.json), one entry per text with one line
  per language. Add or fix the text there, then run `python3 Tools/i18n/generate.py`; it writes the
  iOS and Android files. Keep `{0}`, `{1}` placeholders as they are.
- A new language: add its code to `languages` and a text for every entry. A missing text falls back
  to English; the generator lists how many are missing per language. Also add it to `labels.json` and each vehicle's `note` (below), and to
  `knownRegions` in the Xcode project.
- Names of the extra vehicle values are in [`vehicles/labels.json`](vehicles/labels.json); the short
  note per vehicle is the `note` in each `vehicles/*.vehicle.json`.
- Keep texts short: they must fit on a phone. Longer explanations belong in the texts behind the ⓘ
  buttons (keys ending in `.info`).

## 3. Code

Pull requests for iOS, Android or both are welcome.

- **One platform only is fine.** The iOS and Android apps are kept feature-equal. If your pull
  request changes only one of them, say so; the change will be ported to the other platform
  in a follow-up.
- **Vehicles are JSON files** in [`vehicles/`](vehicles), one per platform, used by both apps.
  Adding a car or fixing a scaling needs no Swift or Kotlin; the format is described in
  [vehicles/README.md](vehicles/README.md). Note in each step's `comment` whether the value is
  confirmed on a real car, and list your sources in `sources`: your own car (with an anonymised
  log in `Logs/`), or a public source whose licence allows it (also add it to [NOTICE.md](NOTICE.md)).
- **Check your change** with `Tools/replay/run.sh` (macOS). If readings change on purpose, run
  `Tools/replay/run.sh expect` and include the updated `Tools/replay/expected.jsonl`.
- **The app only reads.** The OBD client accepts only reading services; please do not add
  anything that writes to or resets control units.
- **No personal data** in commits: anonymise logs, no VINs, no names, no locations.
- **No tracking or network code.** The only internet access is the car report the user sends
  themselves after seeing it. Nothing else goes online, and that stays so.
- Keep the style of the surrounding code. Build both apps if you can, or at least the one you
  changed.

## Licence

By contributing you agree that your contribution is licensed under the [MIT licence](LICENSE)
of this project.
