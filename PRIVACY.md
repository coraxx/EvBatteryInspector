# Privacy

**Short version: EV Battery Inspector collects no data.** There is no account, no analytics, no
advertising, no crash reporting service and no tracking of any kind.

## In the app

- Everything the app reads from your car (cell voltages, temperatures, charge level, odometer,
  vehicle identification number) stays on your phone. It is stored in the app's own folder and
  deleted when you delete the app.
- The app only connects to your OBD adapter (Bluetooth or Wi-Fi). The one exception is a car
  report you send yourself (below); nothing else ever goes to the internet.
- You can export logs and recordings yourself, for example to send them to someone. Nothing is
  sent automatically.
- The app does not use your location.

## Car reports

"Report my car" (Connection screen) helps add support for your car. It checks your adapter, asks
the car the standard OBD questions and reads it once with the chosen vehicle file. It only reads.
The code for every part of it is in this repository.

- Sending a report is always your choice, one report at a time. Nothing is sent in the background.
- Before sending, the app shows you the complete report exactly as it will be sent, with every
  removed value highlighted. You can also share it as a file instead of sending it.
- The vehicle identification number is shortened to its first 11 characters (maker, model, year
  and plant). The last 6 characters, the car's serial number, never leave your phone. Requests that
  read the VIN or control unit serial numbers are left out of the report.
- No location, no name, no e-mail address, no device identifier, no Bluetooth address. The report
  contains only what you type into its fields and what the car and adapter answered.
- Send posts the report to `report.evbi.coraxx.net`, which forwards it to a public issue in this
  repository and keeps nothing. It does not log IP addresses. Reports are public, so anyone can see
  exactly what was sent. The app sends a fixed user agent with only the app version and platform.
- The report server is not online yet. Until it is, Send fails with an error and nothing is
  transmitted; use Share instead.

## Contact

Questions about privacy: open an issue in this repository.
