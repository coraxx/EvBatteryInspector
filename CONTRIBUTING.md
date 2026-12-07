# Contributing

Thanks for helping! There are two ways to contribute, and the first one needs no programming.

## 1. Report your car (no programming needed)

The most valuable help is data from cars the app does not support yet, or where values look wrong.

**Soon:** the app gets a "Report my car" function that runs a short scan, shows you the complete
anonymised report and sends it only when you tap send. See [PRIVACY.md](PRIVACY.md) for what it
contains and what never leaves your phone.

**Until then:** [open an issue](https://github.com/coraxx/EvBatteryInspector/issues/new) and include:

- make, model, model year, battery size (kWh) and battery type if you know it (LFP or NMC)
- your OBD adapter (brand and model)
- what you did and what you expected, with screenshots if helpful
- optionally the OBD log the app writes. **Before attaching a log, anonymise it** with
  `python3 Tools/anonymize-logs.py <folder-with-logs> <output-folder>`. That shortens the
  vehicle identification number to its first 11 characters. Do not post the full VIN.

## 2. Code

Pull requests for iOS, Android or both are welcome.

- **One platform only is fine.** The iOS and Android apps are kept feature-equal. If your pull
  request changes only one of them, say so; the change will be ported to the other platform
  in a follow-up.
- **Vehicle profiles** live in `iOS/EVBatteryInspector/Vehicles/` and
  `Android/app/src/main/java/net/coraxx/evbatteryinspector/vehicles/`. Please note in the
  pull request where each identifier and scaling comes from: your own car (with the log), or a
  public source with its licence. Only use sources whose licence allows it, and add them to
  [NOTICE.md](NOTICE.md).
- **The app only reads.** The OBD client accepts only reading services; please do not add
  anything that writes to or resets control units.
- **No personal data** in commits: anonymise logs, no VINs, no names, no locations.
- **No tracking or network code.** The app does not talk to the internet, and that stays so.
- Keep the style of the surrounding code. Build both apps if you can, or at least the one you
  changed.

## Licence

By contributing you agree that your contribution is licensed under the [MIT licence](LICENSE)
of this project.
