# TestFlight: texts for App Store Connect

The public beta link: <https://testflight.apple.com/join/HfKWPwHQ> (up to 100 testers).
These are the texts entered in App Store Connect → EV Battery Inspector → TestFlight. Keep them in
step with the app and with [PRIVACY.md](../PRIVACY.md). Contact details (name, phone, e-mail) are
entered there only, never here.

## Test Information

**Beta App Description**

> EV Battery Inspector reads the high-voltage battery of an electric car through an OBD-II adapter
> (ELM327 / STN over Bluetooth LE or Wi-Fi, or an OBDLink adapter): every cell voltage, temperature
> sensor, state of health, capacity, current and charge level, live and as recordings over time.
> Charges are found automatically, with the charging curve, a charge target and a power alert. An
> optional arrival forecast estimates the charge left at a destination from the route's climbs.
> CarPlay shows the charge, the battery and the cells.
>
> Free and open source (MIT licence), no account, no ads, no tracking.
>
> Please tell us which car and which adapter you used and what worked or didn't: with "Report my car"
> in the app, as a TestFlight screenshot, or on GitHub: https://github.com/coraxx/EvBatteryInspector/issues

**Feedback Email:** the developer's address.

**Marketing URL:** https://github.com/coraxx/EvBatteryInspector

**Privacy Policy URL:** https://github.com/coraxx/EvBatteryInspector/blob/main/PRIVACY.md

## Beta App Review Information

**Sign-in required:** no (the app has no account).

**Review Notes**

> No account is needed.
>
> HOW TO TEST WITHOUT A CAR
> The app needs an electric car and an OBD-II adapter. Without them, tap "Start demo" on the
> Overview tab (or on the Connection tab). The demo simulates a car and all screens work with it:
> Overview, Details (cell voltages), History, Recordings. The simulated vehicle can be changed on
> the Connection tab. The demo also works on the CarPlay screen ("Start demo").
>
> READ ONLY
> The app only sends diagnostic read requests to the car. It never writes, resets or unlocks
> anything; the requests are limited to reading services in the code.
>
> ADAPTERS / EXTERNAL ACCESSORY
> UISupportedExternalAccessoryProtocols lists com.obdlink for OBDLink adapters connected over
> Bluetooth Classic (MFi). Bluetooth LE and Wi-Fi adapters work without it.
>
> LOCATION
> Location is only used for the optional "Arrival forecast" (off by default, Connection tab). While
> a destination is set, the location is used to follow the route, also in the background during the
> drive (blue indicator); it stops when the destination is removed. "Record position" (also off by
> default) adds positions to a recording. The motion permission is used only for the barometer
> (altitude), when "Record altitude" is turned on.
>
> NETWORK
> Route search goes to Apple, heights along the route to api.open-meteo.com. The only thing sent to
> us is the optional car report: the user sees the complete text and taps Send; the VIN is
> shortened and no personal or device data is included. Reports cannot be sent from the demo.
>
> CARPLAY CATEGORY
> The app has the EV charging entitlement (com.apple.developer.carplay-charging), granted on
> 18 November 2026. The app does not list charging stations. Its CarPlay screen shows the car's own
> battery, mainly while charging: charge level, charging power and curve, time to the charge
> target, and cell voltages and temperatures. We chose the EV charging category because that is
> when the screen is useful, but we are not sure it is the right one. If another category fits
> better, for example Driving Task, we are glad to switch and to adapt the screen to its rules
> (such as refreshing at most every 10 seconds), or to leave CarPlay out until that is settled.
>
> The source code is public: https://github.com/coraxx/EvBatteryInspector

## What to Test (per build)

> First public beta. Please try: connecting your adapter and reading your car; a charge with
> "Start charge" and its charging curve; the CarPlay screen while charging; the arrival forecast on
> a drive. Tell us which car and adapter you used.
