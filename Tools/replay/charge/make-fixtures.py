#!/usr/bin/env python3
"""Writes the two made-up recordings the charge analysis is tested with (test data, not a real car).

rec-fixture-dc: a drive with recuperation, a DC charge with a one-minute pause, then a long
  descent with recuperation while moving. Speed and odometer are known. Expected: one charge.
rec-fixture-nospeed: no speed or odometer. A long descent with jumpy recuperation, a short drain,
  then a steady AC charge that is still going when the recording ends. Expected: one ongoing charge.
Run again only to change the fixtures; then update Tools/replay/charge-expected.txt with run.sh expect.
"""
import json, random
from pathlib import Path

HERE = Path(__file__).parent
random.seed(7)

def sample(t, kW, soc, temp, delta_mv, spd=None, odo=None, pv=None):
    pv = pv or 330 + soc * 0.8
    cur = kW * 1000 / pv
    base = 3.45 + soc / 100 * 0.6
    cells = [round((base + (i % 8) / 7 * delta_mv / 1000 - delta_mv / 2000) * 10000) for i in range(8)]
    o = {"t": round(t, 1), "v": cells, "c": [round((temp - 1 + i * 0.5) * 10) for i in range(4)],
         "soc": round(soc, 3), "pv": round(pv, 3), "cur": round(cur, 3)}
    if spd is not None: o["spd"] = round(spd, 1)
    if odo is not None: o["odo"] = odo
    return o

def write(name, rows):
    (HERE / f"{name}.jsonl").write_text("".join(json.dumps(r, separators=(",", ":")) + "\n" for r in rows))
    meta = {"id": name, "profileID": "ec3", "profileName": "Test fixture", "isDemo": False,
            "start": "2026-12-01T10:00:00Z", "end": "2026-12-01T11:00:00Z", "samples": len(rows), "cellCount": 8}
    (HERE / f"{name}.meta.json").write_text(json.dumps(meta, indent=2) + "\n")

# 1: drive, DC charge, descent
rows, soc, temp, km, last_odo = [], 45.0, 14.0, 1000.0, None
def odo_now():
    global last_odo
    k = int(km)
    if k != last_odo:
        last_odo = k
        return k
    return None
for t in range(0, 600):                      # driving, recuperating every other half minute
    regen = (t // 30) % 2 == 1
    kW = -random.uniform(5, 20) if regen else random.uniform(5, 30)
    spd = random.uniform(30, 70)
    km += spd / 3600
    soc -= kW / 50 / 36
    rows.append(sample(t, kW, soc, temp, 12, spd, odo_now()))
for t in range(600, 900):                    # parked
    rows.append(sample(t, 0.3, soc, temp, 10, 0.0, odo_now()))
soc = 20.0
for t in range(900, 2700):                   # DC charge, 30 min, pause at 1800-1860
    if 1800 <= t < 1860:
        kW = 0.0
    else:
        kW = -55.0 if soc < 60 else -55.0 + (soc - 60) * 1.5
        kW += random.uniform(-0.4, 0.4)
    soc += -kW / 50 / 36
    temp += 0.008
    rows.append(sample(t, kW, soc, temp, 8 + (soc - 20) / 5, 0.0, odo_now()))
for t in range(2700, 2900):                  # parked again
    rows.append(sample(t, 0.3, soc, temp, 10, 0.0, odo_now()))
for t in range(2900, 3500):                  # long descent, recuperating while moving
    spd = 60.0
    km += spd / 3600
    kW = -random.uniform(10, 20)
    rows.append(sample(t, kW, soc, temp, 10, spd, odo_now()))
write("rec-fixture-dc", rows)

# 2: no speed, no odometer
rows, soc, temp = [], 70.0, 12.0
for t in range(0, 480):                      # descent with jumpy recuperation
    kW = -random.uniform(3, 25)
    soc += -kW / 50 / 36
    rows.append(sample(t, kW, soc, temp, 12))
for t in range(480, 600):                    # a short climb
    rows.append(sample(t, 10.0, soc, temp, 12))
for t in range(600, 1500):                   # steady AC charge, still running at the end
    kW = -11.0 + random.uniform(-0.1, 0.1)
    soc += -kW / 50 / 36
    temp += 0.003
    rows.append(sample(t, kW, soc, temp, 9))
write("rec-fixture-nospeed", rows)
print("fixtures written")
