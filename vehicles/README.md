# Vehicle files

Each `*.vehicle.json` describes one vehicle platform: which control units to talk to, which
values to request and how to turn the answer bytes into numbers. Both apps (iOS and Android)
read the same files, so a new car or a corrected scaling is one change here and works on both.

A vehicle file is data, not code. It can only send the read requests it lists, and the apps
reject anything that is not a reading service.

## File

| Key | Meaning |
|---|---|
| `format` | Always `1` for now. |
| `id` | Short unique name, also used in log and recording file names. |
| `engine` | `uds`: the app requests values as described below. `tesla-monitor`: built-in listener, the rest of the file is only the description. `none`: "Other car" (`other.vehicle.json`), for cars without a vehicle file; the app only connects to the adapter so that the car can be reported. |
| `name`, `models` | Shown when choosing the vehicle. |
| `status` | `experimental` (tested on a real car, still being refined) or `community` (from public data, untested). |
| `note` | Short text per language (`de`, `en`, …) shown with the vehicle. |
| `chemistry` | Optional. `lfp`, `nmc` or `nca`: the cell type of every battery the file covers. Leave it out when the models differ. Sets how far a cell may sit from the others before it is marked: 10 mV for LFP, 20 mV otherwise. Shown in the car report. |
| `massKg` | Optional. Typical mass of the cars ready to drive (EU kerb weight with driver), rounded to 50 kg; for files that cover several models, a middle value. Used by the arrival forecast for climbs and descents, where 300 kg off changes the result by about 1 % charge per 500 m. |
| `nominalOptions` | Usable capacities in kWh to choose from when the car does not report its state of health. |
| `scan` | Default address and protocol for the scan tool. |
| `demo` | Which simulated car the demo mode uses. `sample`: answer from `obd-log-<id>-sample.txt` in this folder (see below). |
| `sources` | Where the identifiers come from. Only use sources whose licence allows it. |
| `units` | Control units by name: `protocol` (ELM `ATSP` number: `6` = 11-bit CAN 500k, `7` = 29-bit CAN 500k), `tx` request address, `rx` answer address. |
| `setup` | Steps run once after connecting. Their values are kept and shown with every reading. |
| `poll` | Steps run on every reading cycle. |
| `derived` | Values worked out from others after each cycle. |

## Steps

A step reads one data identifier (UDS service 22) from one unit:

```json
{ "unit": "battery", "did": "D498", "every": 5, "outputs": [
  { "type": "u16", "target": "soc", "div": 10, "raw": [0, 1000] } ] }
```

| Key | Meaning |
|---|---|
| `unit` | Name from `units`. The app switches protocol and addresses only when the unit changes. |
| `did` | Data identifier as 4 hex digits. |
| `vin: true` | Instead of `did`: read the vehicle identification number (F190) from this unit. |
| `every` | Only every n-th cycle (cycle 0 included). Default 1. |
| `unless` | Skip the step when this field was already set in the current cycle (a fallback). |
| `retryAfter` | Setup only: if the read fails, send this request (e.g. `1003`, extended session) and try once more. |
| `series` | Instead of `did`: a list of `[first, last]` identifier ranges, one value each, decoded with `item`. |
| `remember` | With `series`: after the first full pass only ask the identifiers that answered. |
| `outputs` | What to take from the answer, see below. |
| `comment` | Free text: what the value is and whether it is confirmed on a real car. |

An identifier the car refuses as unknown is not asked again during the session.

## Outputs

The answer bytes after the echoed identifier are decoded, scaled and checked:

`value = raw × mul ÷ div + add`, then `abs` if set, then multiplied by the field named in `times`.

| Key | Meaning |
|---|---|
| `type` | `u8`, `s8`, `u16`, `u24`, `u32`, `s16`, `s32` (big-endian, at byte `at`, default 0), `u16le` (little-endian), `uint` (all bytes, up to 4), `u8[]` / `s8[]` / `u16[]` (a list from byte `at` to the end of the answer), `ascii` (printable characters), `dmy` (three bytes day, month, two-digit year). |
| `at` | Byte offset; for lists the first byte. |
| `count` | Lists: at most this many values. |
| `append` | Lists: add to the list an earlier step set in the same cycle (cell voltages spread over several identifiers) instead of replacing it. |
| `mul`, `div`, `add` | Scaling, defaults 1, 1, 0. |
| `abs` | Use the absolute value. |
| `times`, `needs` | Multiply by another field of the snapshot; skip the output while that field is unknown. |
| `raw` | `[min, max]` the raw number must lie in, `null` for open. Otherwise the output is skipped. |
| `value` | `[min, max]` for the scaled value; for lists, values outside are dropped. |
| `skipRaw` | Raw values that mean "not present" (lists and series drop them). |
| `clamp` | `[min, max]` the scaled value is limited to. |
| `target` | Field of the battery snapshot (list below). |
| `extra` | Instead of `target`: `[group, label]` keys from `labels.json`, shown as an additional value. |
| `decimals`, `unit` | Formatting of an extra. `format: "integer"` shows a whole number without thousands separator (counters). |
| `map`, `mapOther` | For extras: raw value → label key; `mapOther` for any other value, `{raw}` is replaced by the number. |

Fields: `cellVoltages` (V, list), `cellHealth` (%, list), `temperatures` (°C, list), `soc`,
`socDisplay`, `soh` (%), `packVoltage` (V), `current` (A, positive = discharge),
`energyRemainingKWh`, `capacityKWh`, `aux12V` (V), `reportedTempMin`, `reportedTempMax` (°C),
`odometerKm`, `speedKmh`.

## Derived values

| `op` | Result |
|---|---|
| `sum` | Sum of the list in `from`, if it was read in this cycle. |
| `linear` | `from × mul + add`, limited by `clamp`. |
| `percentOf` | `from[0] × from[1] ÷ 100`, e.g. remaining energy from capacity and SOC. |
| `ratioToNominal` | `from ÷ chosen nominal capacity × 100`, e.g. state of health. Skipped without a nominal capacity. |

`when: "missing"` (default) only fills the field when no step set it in this cycle, `"empty"` only
while the field has no value at all, `"always"` overwrites it. `sum` only uses a list read in the
same cycle.
`estimate: true` marks the value as estimated in the app.

## Testing

`Logs/` holds anonymised logs from real cars. `Tools/replay` plays them back through the
vehicle files, so a change can be checked without the car.

A vehicle file without a real log yet gets a sample log here, `obd-log-<id>-sample.txt`: answers
taken from the source's test data or built from plausible values, never a recording of a real
car. Its first lines say which. The replay checks it and the demo mode answers from it
(`"demo": { "kind": "sample" }`). Replace it with a real, anonymised log in `Logs/` once someone
has tried the car.
