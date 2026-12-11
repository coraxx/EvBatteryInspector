# Privacy

**Short version: EV Battery Inspector collects no data.** There is no account, no analytics, no
advertising, no crash reporting service and no tracking of any kind. Only two things you start
yourself leave the phone: a car report you send, and the route requests of the arrival forecast
when you turned it on (below).

## In the app

- Everything the app reads from your car (cell voltages, temperatures, charge level, odometer,
  vehicle identification number) stays on your phone. It is stored in the app's own folder and
  deleted when you delete the app.
- The app only connects to your OBD adapter (Bluetooth or Wi-Fi). The exceptions are a car
  report you send yourself and the arrival forecast when you turned it on (both below); nothing
  else ever goes to the internet.
- You can export logs and recordings yourself, for example to send them to someone. Nothing is
  sent automatically. When a recording holds positions ("Record position", below), the app asks
  first whether they go along; without them is the default.
- "Backup & restore" (Connection screen) writes your cars, their history, the recordings and a
  few settings into one file, to take them to a new phone. The file contains the full vehicle
  identification numbers and, if you recorded them, positions; it goes only where you send or
  save it yourself.
- The app only uses your location for the arrival forecast (below), while a destination is set,
  and for "Record position". A charger name you type in charge mode is kept with the recording on
  your phone only.
- "Record position" (Connection screen) is off until you turn it on. While a real car is
  connected, the recording stores the phone's position about every two seconds, so a drive can
  later be shown on a map. The positions stay in your recordings on the phone; nothing is sent.
- "Record altitude" (Connection screen) is off until you turn it on. While a car is connected it
  reads the phone's air pressure sensor (barometer) and stores how many metres higher or lower you
  are than at the start of the recording. No location and no GPS are used. The values stay in your
  recordings on the phone. On iOS this needs the "Motion & Fitness" permission; you can turn the
  switch off at any time, and change the permission later in the iPhone's Settings.
- Charge mode notifications (target reached, power dropped) are created on the phone itself; no
  push service is involved.

## Arrival forecast

"Arrival forecast" (Connection screen, or the card on the overview) is off until you turn it on.
It estimates the charge on arrival from the route's climbs and descents and your car's
consumption on its last drives.

- The app uses your location only while a destination is set. It goes on with the screen off or
  another app in front, so the forecast follows the drive; iOS shows this with the blue location
  indicator, Android with the app's notification. Removing the destination, ending the connection
  or turning the forecast off stops it. On iOS this needs the "While Using the App" location
  permission, on Android the location permission; you can take it back at any time in the
  phone's settings.
- To find the destination, the search text goes to Apple (iPhone) or to the phone's own place
  search, the geocoder (Android).
- To plan the route, your position and the destination go to Apple Maps (iPhone) or to the
  OpenStreetMap routing server `valhalla1.openstreetmap.de`, run by the FOSSGIS association
  (Android). Up to three suggested routes come back, so you can pick another one.
- For the heights, points along the suggested routes (about every 200 m, at most about 500 per
  destination; where routes overlap only once) go to `api.open-meteo.com`. If that fails,
  "Try again" asks for the heights once more.
- These requests carry only the places and a fixed user agent with the app version and platform.
  They are made once per destination, and again from where you are when you leave the route
  (at most once a minute). Nothing about you or your car goes with them.
- The route, its heights and the forecast stay on your phone and are not stored in recordings.

## Car reports

"Report my car" (Connection screen) helps add support for your car. It checks your adapter, asks
the car the standard OBD questions and reads it once with the chosen vehicle file. It only reads.
The code for every part of it is in this repository.

The optional guided test reads the car again in a few situations you choose (parked, heater on,
charging, rolling) and adds to the report only the values or answer bytes that changed between
them, plus the answers read in the first situation. Like the rest of the report, these are only
the car's own answers. Answers that contain the end of the VIN are left out.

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

## Contact

Questions about privacy: open an issue in this repository.
