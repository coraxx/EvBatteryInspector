# Privacy

**Short version: EV Battery Inspector collects no data.** There is no account, no analytics, no
advertising, no crash reporting service and no tracking of any kind.

## In the app

- Everything the app reads from your car (cell voltages, temperatures, charge level, odometer,
  vehicle identification number) stays on your phone. It is stored in the app's own folder and
  deleted when you delete the app.
- The app only connects to your OBD adapter (Bluetooth or Wi-Fi). It does not connect to the
  internet.
- You can export logs and recordings yourself, for example to send them to someone. Nothing is
  sent automatically.
- The app does not use your location.

## Diagnostic reports (planned)

A future version will let you send a diagnostic report to help add support for your car. This
will work as follows, and the code for every part of it is in this repository:

- Sending a report is always your choice, one report at a time. Nothing is sent in the background.
- Before sending, the app shows you the complete report exactly as it will be sent, with every
  removed or shortened value highlighted.
- The vehicle identification number is shortened to its first 11 characters (maker, model, year
  and plant). The last 6 characters, the car's serial number, never leave your phone.
- No location, no name, no e-mail address, no device identifier, no Bluetooth address.
- The report server forwards the report to a public issue in this repository and keeps nothing.
  It does not log IP addresses. Reports are public, so anyone can see exactly what was sent.

This file will be updated before that feature is released.

## Contact

Questions about privacy: open an issue in this repository.
