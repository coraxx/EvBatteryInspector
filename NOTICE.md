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

The Stellantis "Smart Car" platform (Citroën ë-C3 and relatives) was worked out on a real car
with this app; see `iOS/EVBatteryInspector/Vehicles/SmartCarProfile.swift`.

Trademarks and vehicle names belong to their owners. This project is not affiliated with or
endorsed by any vehicle maker or adapter maker.
