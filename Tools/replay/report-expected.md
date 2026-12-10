## Vehicle
- Car: Citroën ë-C3 2025 '''
- Battery: 44 kWh LFP
- VIN: VR7TEST0000****** (last 6 characters removed)
- Vehicle file: ec3 (Citroën ë-C3)
- Cell type (vehicle file): LFP

### Note

SOC looks 3 % too high.
My VIN is VR7TEST0000******, '''oops'''

## Adapter
- Connection: OBDLink via Bluetooth (MFi)
- ATI: `ELM327 v1.4b`
- AT@1: `OBDLink MX+`
- STI: `STN2255 v5.10.3`
- STDI: `OBDLink MX+ r1.2`
- 12 V at the OBD port: 11.6V
- Flow control commands: supported
- Requests: 40, answered: 37, average 290 ms
- Longest answer: 203 bytes
- Adapter errors: BUFFERFULL (2), CANERROR (1)
- Verdict: **limited** (adapterErrors, slow, lowVoltage)

## Standard OBD-II (7DF 0100)
- Protocol: A6

```
7E8064100BE3FA813
7EC06410098188013
```

## Vehicle file test
- Result: OK
- SOC (BMS): 61.6 %
- SOC (display): 58.8 %
- SOH: 95.0 % (estimate)
- Pack voltage: 333.2 V
- Current: -26.8 A
- Cells: 100, 3.313–3.340 V
- Temperature sensors: 16, 26.0–31.0 °C
- Capacity: 36.1 kWh
- 12 V battery: 14.13 V
- Odometer: 1673 km
- fullCycles: 5
- unitSoftware: CB_014 `x`

<details><summary>Requests and answers (2)</summary>

```
> ATSH6B4  < OK
> 22D498  < 62D4980267
```

</details>

## Situations
- Read: Parked, ignition on; Heater or A/C on; Charging; Rolling

Values that changed:

| Value | Parked | Heater | Charging | Rolling |
|---|---|---|---|---|
| SOC (BMS) | 61.6 % | 61.6 % | 62.0 % | 61.6 % |
| Pack voltage | 333.2 V | 332.9 V | 341.2 V | 333.2 V |
| Current | -26.8 A | -40.3 A | 31.5 A | -8.4 A |
| heaterPower | – | 4.2 kW | – | – |
| Speed | – | – | – | 4.4 km/h |

---
EV Battery Inspector 1.8 (32) · iOS 27.1 · report format 1
