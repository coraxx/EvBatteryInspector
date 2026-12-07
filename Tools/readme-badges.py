#!/usr/bin/env python3
"""Keeps the two vehicle badges at the top of README.md in step with vehicles/*.vehicle.json.

  python3 Tools/readme-badges.py          update README.md
  python3 Tools/readme-badges.py --check  fail if README.md is out of date

Tested: status "experimental" ("Tested on a real car"). Untested: status "community".
"""
import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
README = ROOT / "README.md"


def platforms(n):
    return f"{n}%20platform" + ("" if n == 1 else "s")


def main():
    statuses = [json.loads(p.read_text(encoding="utf-8"))["status"]
                for p in sorted((ROOT / "vehicles").glob("*.vehicle.json"))]
    tested, untested = statuses.count("experimental"), statuses.count("community")
    text = README.read_text(encoding="utf-8")
    new = re.sub(r"badge/tested%20on%20a%20car-\d+%20platforms?-",
                 f"badge/tested%20on%20a%20car-{platforms(tested)}-", text)
    new = re.sub(r"badge/untested-\d+%20platforms?-",
                 f"badge/untested-{platforms(untested)}-", new)
    if "badge/tested%20on%20a%20car-" not in new or "badge/untested-" not in new:
        sys.exit("README.md: the vehicle badges are missing")
    if new == text:
        print(f"OK: the README badges show {tested} tested and {untested} untested vehicle files.")
    elif "--check" in sys.argv:
        sys.exit("README.md badges are out of date, run python3 Tools/readme-badges.py")
    else:
        README.write_text(new, encoding="utf-8")
        print(f"README.md badges updated: {tested} tested, {untested} untested.")


if __name__ == "__main__":
    main()
