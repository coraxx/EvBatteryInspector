#!/usr/bin/env python3
"""Merges texts into i18n/strings.json: reads {"key": {"en": ..., "de": ...}} from stdin.
Existing languages of a key are kept unless the input gives them again."""
import json, sys
from pathlib import Path
path = Path(__file__).resolve().parents[2] / "i18n" / "strings.json"
data = json.loads(path.read_text(encoding="utf-8")) if path.exists() else {
    "comment": "All texts of both apps. Edit here, then run python3 Tools/i18n/generate.py. {0}, {1} are placeholders.",
    "languages": ["en", "de"], "strings": {}, "infoPlist": {}}
new = json.load(sys.stdin)
section = "infoPlist" if "--plist" in sys.argv else "strings"
for key, entry in new.items():
    data[section].setdefault(key, {}).update(entry)
data["strings"] = dict(sorted(data["strings"].items()))
path.write_text(json.dumps(data, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
print(f"{len(new)} merged, {len(data['strings'])} texts in total")
