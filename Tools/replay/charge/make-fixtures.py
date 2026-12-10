#!/usr/bin/env python3
"""Writes the two made-up recordings the charge analysis is tested with (test data, not a real car).

rec-fixture-dc: a drive with recuperation, a DC charge with a one-minute pause, then a long
  descent with recuperation while moving. Speed and odometer are known. Expected: one charge.
rec-fixture-nospeed: no speed or odometer. A long descent with jumpy recuperation, a short drain,
  then a steady AC charge that is still going when the recording ends. Expected: one ongoing charge.
rec-fixture-marked: charge mode (chargeMarks). Parked, warming the pack, mark, plug in, a DC charge
  with a 200-second pause (longer than the automatic search allows), unplug, end of the mark; then an
  unmarked AC charge and a drive. The mark carries type and charger name. Expected: one marked
  charge from the mark on, one found charge.
rec-fixture-late: an AC charge running for five minutes before the mark, which never ends (app
  stopped). Expected: one marked charge from the first charging moment, cut off.
rec-fixture-hill: a drive over a hill with altitude from the phone's barometer (alt, with jitter):
  speeding up, climbing 80 m, descending 60 m with recuperation, braking to a stop. Expected: no
  charge; the drive check (drive-expected.txt) covers distance, acceleration and climb.
Run again only to change the fixtures; then update Tools/replay/charge-expected.txt with run.sh expect.
"""
import json, random
from pathlib import Path

HERE = Path(__file__).parent
random.seed(7)

def sample(t, kW, soc, temp, delta_mv, spd=None, odo=None, pv=None, alt=None):
    pv = pv or 330 + soc * 0.8
    cur = kW * 1000 / pv
    base = 3.45 + soc / 100 * 0.6
    cells = [round((base + (i % 8) / 7 * delta_mv / 1000 - delta_mv / 2000) * 10000) for i in range(8)]
    o = {"t": round(t, 1), "v": cells, "c": [round((temp - 1 + i * 0.5) * 10) for i in range(4)],
         "soc": round(soc, 3), "pv": round(pv, 3), "cur": round(cur, 3)}
    if spd is not None: o["spd"] = round(spd, 1)
    if odo is not None: o["odo"] = odo
    if alt is not None: o["alt"] = round(alt, 1)
    return o

START = 1796119200   # 2026-12-01T10:00:00Z, the start of every fixture

def write(name, rows, marks=None):
    (HERE / f"{name}.jsonl").write_text("".join(json.dumps(r, separators=(",", ":")) + "\n" for r in rows))
    meta = {"id": name, "profileID": "ec3", "profileName": "Test fixture", "isDemo": False,
            "start": "2026-12-01T10:00:00Z", "end": "2026-12-01T11:00:00Z", "samples": len(rows), "cellCount": 8}
    if marks is not None:
        meta["chargeMarks"] = [{"start": START + m[0]} | ({} if m[1] is None else {"end": START + m[1]}) | (m[2] if len(m) > 2 else {})
                               for m in marks]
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

# 3: charge mode with a long pause, then an unmarked charge
rows, soc, temp = [], 30.0, 8.0
for t in range(0, 240):                      # parked
    rows.append(sample(t, 0.2, soc, temp, 11, 0.0, 2000))
for t in range(240, 300):                    # warming the pack before plugging in
    temp += 0.02
    rows.append(sample(t, 4.0, soc, temp, 11, 0.0, None))
for t in range(300, 360):                    # plugged in, the charger starting
    rows.append(sample(t, 0.0, soc, temp, 11, 0.0, None))
for t in range(360, 1500):                   # DC charge, paused 600-800
    kW = 0.0 if 600 <= t < 800 else -48.0 + random.uniform(-0.4, 0.4)
    soc += -kW / 50 / 36
    temp += 0.006
    rows.append(sample(t, kW, soc, temp, 9, 0.0, None))
for t in range(1500, 1800):                  # unplugged, parked
    rows.append(sample(t, 0.2, soc, temp, 10, 0.0, None))
for t in range(1800, 2400):                  # AC charge without charge mode
    kW = -7.2 + random.uniform(-0.05, 0.05)
    soc += -kW / 50 / 36
    rows.append(sample(t, kW, soc, temp, 9, 0.0, None))
km = 2000.0
for t in range(2400, 2600):                  # driving off
    km += 50 / 3600
    rows.append(sample(t, 15.0, soc, temp, 12, 50.0, int(km) if int(km) != 2000 else None))
write("rec-fixture-marked", rows, marks=[(290, 1560, {"kind": "dc", "place": "Test, station"})])

# 4: charge mode started late, never ended
rows, soc, temp = [], 55.0, 15.0
for t in range(0, 100):                      # parked
    rows.append(sample(t, 0.2, soc, temp, 10, 0.0, 3000 if t == 0 else None))
for t in range(100, 1300):                   # AC charge; the mark comes at 400
    kW = -11.0 + random.uniform(-0.1, 0.1)
    soc += -kW / 50 / 36
    rows.append(sample(t, kW, soc, temp, 9, 0.0, None))
write("rec-fixture-late", rows, marks=[(400, None)])

# 5: a drive over a hill with barometer altitude
rows, soc, temp, km, last_odo = [], 60.0, 18.0, 5000.0, None
spd, alt = 0.0, 0.0
for t in range(0, 900):
    if t < 30: spd = t * 2.4                              # 0 -> 72 km/h in 30 s (0.67 m/s²)
    elif t >= 880: spd = max(0.0, spd - 3.6)              # braking, 1 m/s²
    if 60 <= t < 460: alt += 0.2                          # climbing 80 m
    elif 500 <= t < 800: alt -= 0.2                       # descending 60 m
    kW = 25.0 if 60 <= t < 460 else (-12.0 if 500 <= t < 800 else 8.0)
    km += spd / 3600
    soc -= kW / 50 / 36
    rows.append(sample(t, kW, soc, temp, 15 if kW > 20 else 10, spd, odo_now(), alt=alt + random.uniform(-0.4, 0.4)))
write("rec-fixture-hill", rows)
print("fixtures written")
