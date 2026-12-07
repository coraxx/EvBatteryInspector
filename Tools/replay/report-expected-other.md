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

---
EV Battery Inspector 1.8 (31) · iOS 26.2 · report format 1
