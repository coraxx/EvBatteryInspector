# Third-party sources

EV Battery Inspector contains no code from other projects. The diagnostic identifiers, addresses
and scalings for some vehicles were taken from the following public sources. Many thanks to
their authors.

| Vehicles | Source | Licence |
|---|---|---|
| Stellantis e-CMP (Peugeot e-208/e-2008, Opel Corsa-e/Mokka-e, …) | [EscoEvObdScanner](https://github.com/EsaHub/EscoEvObdScanner) car file by Esa Pelttari | CC BY 4.0 |
| VW group MEB (VW ID., Škoda Enyaq/Elroq, Cupra Born, Audi Q4 e-tron) | [evDash](https://github.com/nickn17/evDash) (`CarVWID3.cpp`) | MIT |
| VW group MEB | [OBDb Volkswagen ID.4 signal set](https://github.com/OBDb/Volkswagen-ID.4) | CC BY-SA 4.0 |
| Tesla Model 3 / Y | [model3dbc](https://github.com/joshwardell/model3dbc) by Josh Wardell | MIT |
| Hyundai/Kia E-GMP, Hyundai Kona / Kia e-Niro, VW e-up!, Renault Zoe ZE50 | [evDash](https://github.com/nickn17/evDash) by NiCK.n17 (`CarHyundaiEgmp.cpp`, `CarKiaEniro.cpp`, `CarVWUpMii.cpp`, `CarRenaultZoe.cpp`); the Kona and E-GMP sample logs use its test data | MIT |
| MG4, BYD Atto 3, Jaguar I-Pace | [Open Vehicle Monitoring System 3](https://github.com/openvehicles/Open-Vehicle-Monitoring-System-3) (`vehicle_mgev`, `vehicle_byd_atto3`, `vehicle_jaguaripace`) | MIT |

The arrival forecast uses these services at run time, only when the user turned it on; no
data from them is part of this repository:

| What | Source | Licence |
|---|---|---|
| Heights along the route | [Open-Meteo Elevation API](https://open-meteo.com/en/docs/elevation-api) (Copernicus DEM GLO-90) | CC BY 4.0 |
| Route on Android | [Valhalla](https://github.com/valhalla/valhalla) on the FOSSGIS server valhalla1.openstreetmap.de, map data © [OpenStreetMap](https://www.openstreetmap.org/copyright) contributors | ODbL |
| Route and place search on iOS | Apple MapKit | Apple's terms |

The vehicle masses (`massKg`) are typical published kerb weights, rounded to 50 kg.

The Stellantis "Smart Car" platform (Citroën ë-C3 and relatives) was worked out on a real car
with this app; see `vehicles/ec3.vehicle.json`.

Trademarks and vehicle names belong to their owners. This project is not affiliated with or
endorsed by any vehicle maker or adapter maker.
