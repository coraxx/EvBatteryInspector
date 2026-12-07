#!/usr/bin/env python3
"""Anonymise the app's OBD logs and recordings before they are shared.

  anonymize-logs.py SOURCE_DIR DEST_DIR

Copies obd-log-*.txt, rec-*.meta.json, rec-*.jsonl and rec-*.jsonl.zlib from SOURCE_DIR
(and its subfolders) to DEST_DIR with the same layout, and masks the serial part of every
vehicle identification number (VIN) it finds:

  WVWZZZ1KZ8W123456  ->  WVWZZZ1KZ8W000000

The first 11 characters stay, because they only say maker, model, model year and plant,
which is what is needed to tell cars apart. The last 6 are the car's serial number.

VINs are found in the "vin" field of recordings and in the answers to the VIN requests
(UDS 22 F190, OBD 09 02) in the text logs, where they appear as hex and may be split over
several CAN frames. Demo VINs (containing "DEMO") are left alone. Other files are not
copied. The script exits with an error if any original serial is still found afterwards.
"""
import json
import re
import sys
import zlib
from pathlib import Path

VIN_RE = re.compile(r"\b[A-HJ-NPR-Z0-9]{17}\b")
HEX_LINE_RE = re.compile(r"> (?:22 ?F1 ?90|09 ?02)\s+< (.*)$")


def masked(vin: str) -> str:
    return vin[:11] + "000000"


def hex_of(text: str) -> str:
    return text.encode("ascii").hex().upper()


def vins_in_log(text: str) -> set[str]:
    """Reads VINs out of the hex answers to VIN requests, whatever frame markers sit between."""
    found = set()
    for line in text.splitlines():
        m = HEX_LINE_RE.search(line)
        if not m:
            continue
        # Drop frame indices like "1:" and keep only hex digits; the VIN's 17 ASCII bytes then
        # sit somewhere in the remaining string.
        digits = re.sub(r"\b[0-9A-F]:", "", m.group(1))
        digits = re.sub(r"[^0-9A-F]", "", digits)
        for start in range(0, len(digits) - 33, 1):
            chunk = digits[start:start + 34]
            try:
                text17 = bytes.fromhex(chunk).decode("ascii")
            except (ValueError, UnicodeDecodeError):
                continue
            if VIN_RE.fullmatch(text17):
                found.add(text17)
    return found


def serial_hex_pattern(vin: str) -> re.Pattern:
    """Matches the hex of the serial even when a frame marker or CAN header splits it."""
    pairs = re.findall("..", hex_of(vin[11:]))
    gap = r"(?:\s+(?:[0-9A-F]{3,8})?[0-9A-F]:|\s+[0-9A-F]{3,8}(?=[0-9A-F]{2}))?"
    return re.compile(gap.join(pairs))


def mask_hex(text: str, vin: str) -> str:
    replacement_pairs = re.findall("..", hex_of(masked(vin)[11:]))

    def repl(m: re.Match) -> str:
        # Keep any frame markers inside the match, replace only the six byte pairs.
        out, i = [], 0
        s = m.group(0)
        pos = 0
        for pair in re.findall("..", hex_of(vin[11:])):
            j = s.index(pair, pos)
            out.append(s[pos:j])
            out.append(replacement_pairs[i])
            i += 1
            pos = j + 2
        out.append(s[pos:])
        return "".join(out)

    return serial_hex_pattern(vin).sub(repl, text)


def main() -> int:
    if len(sys.argv) != 3:
        print(__doc__)
        return 2
    src, dst = Path(sys.argv[1]), Path(sys.argv[2])
    files = [p for p in src.rglob("*") if p.is_file() and (
        (p.name.startswith("obd-log-") and p.suffix == ".txt") or
        (p.name.startswith("rec-") and (p.name.endswith(".meta.json") or p.name.endswith(".jsonl")
                                        or p.name.endswith(".jsonl.zlib"))))]

    # First pass: collect every real VIN.
    vins: set[str] = set()
    for p in files:
        if p.suffix == ".txt":
            vins |= vins_in_log(p.read_text(encoding="utf-8", errors="replace"))
        elif p.name.endswith(".meta.json"):
            v = json.loads(p.read_text(encoding="utf-8")).get("vin")
            if v and VIN_RE.fullmatch(v):
                vins.add(v)
    vins = {v for v in vins if "DEMO" not in v}
    print(f"{len(vins)} VIN(s) found, masking the last 6 characters.")

    for p in files:
        out = dst / p.relative_to(src)
        out.parent.mkdir(parents=True, exist_ok=True)
        if p.name.endswith(".zlib"):
            data = zlib.decompress(p.read_bytes(), -15).decode("utf-8")
            for v in vins:
                data = data.replace(v, masked(v))
            c = zlib.compressobj(9, zlib.DEFLATED, -15)
            out.write_bytes(c.compress(data.encode("utf-8")) + c.flush())
        else:
            data = p.read_text(encoding="utf-8")
            for v in vins:
                data = data.replace(v, masked(v))
                if p.suffix == ".txt":
                    data = mask_hex(data, v)
            out.write_text(data, encoding="utf-8")

    # Check: nothing of any serial may be left, in text or hex, with frame markers removed.
    leaks = []
    for p in dst.rglob("*"):
        if not p.is_file():
            continue
        raw = p.read_bytes()
        if p.name.endswith(".zlib"):
            raw = zlib.decompress(raw, -15)
        text = raw.decode("utf-8", errors="replace")
        flat = re.sub(r"[^0-9A-F]", "", re.sub(r"\b[0-9A-F]:", "", text.upper()))
        for v in vins:
            if v[11:] in text or v in text or hex_of(v[11:]) in flat:
                leaks.append(f"{p}: {v}")
    if leaks:
        print("Not clean:\n  " + "\n  ".join(leaks))
        return 1
    print(f"{len(files)} files written to {dst}, no serial left.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
