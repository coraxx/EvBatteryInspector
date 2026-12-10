## Vehicle
- Car: not given
- Battery: not given
- VIN: KNATEST0000****** (last 6 characters removed)
- Vehicle file: none, car not in the list yet

## Adapter
- Connection: Bluetooth LE
- ATI: `ELM327 v1.5`
- AT@1: `OBDII to RS232 Interpreter`
- STI: `?`
- STDI: `?`
- 12 V at the OBD port: 12.4V
- Flow control commands: supported
- Requests: 9, answered: 8, average 300 ms
- Longest answer: 20 bytes
- Adapter errors: none
- Verdict: **limited** (slow)

## Standard OBD-II (7DF 0100)
- Protocol: A6

```
7E8 06 41 00 98 3B 80 13
7EB 06 41 00 80 00 00 01
```

## Control units
- Search: 11-bit 600–7FF and 29-bit 18DAxxF1, tester present (3E00)

| Request | Answer | Name (F197) | Part number (F187) | Supplier (F18A) |
|---|---|---|---|---|
| 6A2 | 682 | BMS | 9800000080 | Test / Supplier |
| 7E0 | 7E8 | – | – | – |
| 18DA44F1 | 18DAF144 | OBC | – | – |

## Known vehicle files on this car
- ec3: battery 6A2 D498: answers (2 bytes)
- meb: battery 17FC007B 1E3B: timeout

## Vehicle file test
- Result: skipped, no vehicle file for this car yet

## Situations
- Read: Parked, ignition on; Heater or A/C on; Rolling
- Search: quick: the identifiers the vehicle files read, standard OBD-II values
- Identifiers that answered: 5

Bytes that changed, counted from 0 after the echoed request:

| Request | Bytes | Parked | Heater | Rolling |
|---|---|---|---|---|
| 7E0 010D | 0 | 00 | 00 | 05 |
| 7E0 0142 | 1 | 98 | 20 | 20 |
| 6A2 22D498 | 1 | 54 | 50 | 50 |
| 18DA44F1 22D40F | 0 | 00 | 01 | 01 |
| 18DA44F1 22D40F | 2–12 | 2233445566778899… | DDCCBBAA99887766… | DDCCBBAA99887766… |
| 6A2 22D4B0 | 0 | 01 | 11 | – |
| 6A2 22D4B0 | 2 | 03 | 13 | – |
| 6A2 22D4B0 | 4 | 05 | 15 | – |
| 6A2 22D4B0 | 6 | 07 | 17 | – |

1 more changed byte ranges left out to keep the report small.

<details><summary>Answers in the first situation they were read (5)</summary>

```
7E0 010D: 00
7E0 0142: 3A98
6A2 22D498: 0154
18DA44F1 22D40F: 00112233445566778899AABBCCDDEEFF00
6A2 22D4B0: 0102030405060708090A
```

</details>

---
EV Battery Inspector 1.8 (31) · iOS 26.2 · report format 1
