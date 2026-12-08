#!/usr/bin/env python3
"""Generates the iOS and Android string files from i18n/strings.json.

  python3 Tools/i18n/generate.py          writes the files
  python3 Tools/i18n/generate.py --check  fails if a generated file is out of date or a text is wrong

i18n/strings.json is the only place texts are written and translated:

  {
    "languages": ["en", "de", ...],          English first, it is the fallback
    "strings": {
      "connection.title": { "en": "Connection", "de": "Verbindung" },
      "cells.count": { "en": "{0} cells", "de": "{0} Zellen", "comment": "for translators" }
    },
    "infoPlist": { "NSBluetoothAlwaysUsageDescription": { "en": "...", ... } }
  }

{0}, {1} … are placeholders and must appear in every translation. A missing translation falls back
to English.

Output:
  iOS/EVBatteryInspector/Localization/Localizable.xcstrings   string catalog
  iOS/EVBatteryInspector/Localization/InfoPlist.xcstrings     permission texts
  iOS/EVBatteryInspector/Localization/L.swift                 L.connectionTitle, L.cellsCount(n)
  Android/app/src/main/res/values[-xx]/strings.xml            R.string.connection_title
  Android/.../evbatteryinspector/i18n/L.kt                    the same L.connectionTitle for Kotlin
"""
import json
import re
import sys
from pathlib import Path
from xml.sax.saxutils import escape

ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT / "i18n" / "strings.json"
IOS_DIR = ROOT / "iOS" / "EVBatteryInspector" / "Localization"
ANDROID_RES = ROOT / "Android" / "app" / "src" / "main" / "res"
ANDROID_L = ROOT / "Android" / "app" / "src" / "main" / "java" / "net" / "coraxx" / "evbatteryinspector" / "i18n" / "L.kt"
PLACEHOLDER = re.compile(r"\{(\d)\}")
# Android resource folders for language codes that differ from the plain code.
ANDROID_FOLDER = {"nb": "values-nb", "pt": "values-pt", "zh-Hans": "values-zh-rCN"}


def camel(key: str) -> str:
    parts = re.split(r"[._\-]", key)
    return parts[0] + "".join(p[:1].upper() + p[1:] for p in parts[1:])


def android_name(key: str) -> str:
    return re.sub(r"[^a-z0-9_]", "_", key.replace(".", "_").lower())


def args_in(text: str) -> set[int]:
    return {int(n) for n in PLACEHOLDER.findall(text)}


def ios_format(text: str) -> str:
    text = text.replace("%", "%%")
    return PLACEHOLDER.sub(lambda m: f"%{int(m.group(1)) + 1}$@", text)


def android_text(text: str, has_args: bool) -> str:
    if has_args:
        text = text.replace("%", "%%")
        text = PLACEHOLDER.sub(lambda m: f"%{int(m.group(1)) + 1}$s", text)
    text = escape(text).replace("\\", "\\\\").replace("'", "\\'").replace('"', '\\"').replace("\n", "\\n")
    if text.startswith("@") or text.startswith("?"):
        text = "\\" + text
    return text


def load():
    data = json.loads(SOURCE.read_text(encoding="utf-8"))
    languages = data["languages"]
    strings = data["strings"]
    errors = []
    for key, entry in strings.items():
        if "en" not in entry:
            errors.append(f"{key}: no English text")
            continue
        want = args_in(entry["en"])
        if want and want != set(range(len(want))):
            errors.append(f"{key}: placeholders must be {{0}}, {{1}} … without gaps")
        for lang, text in entry.items():
            if lang == "comment":
                continue
            if lang not in languages:
                errors.append(f"{key}: unknown language {lang}")
            elif args_in(text) != want:
                errors.append(f"{key} [{lang}]: placeholders {sorted(args_in(text))} instead of {sorted(want)}")
    names = {}
    for key in strings:
        n = android_name(key)
        if n in names:
            errors.append(f"{key} and {names[n]} give the same Android name {n}")
        names[n] = key
    if errors:
        sys.exit("i18n/strings.json:\n  " + "\n  ".join(errors))
    return languages, strings, data.get("infoPlist", {})


def xcstrings(languages, entries, formatter):
    catalog = {"sourceLanguage": "en", "strings": {}, "version": "1.0"}
    for key in sorted(entries):
        entry = entries[key]
        units = {}
        for lang in languages:
            if lang in entry:
                units[lang] = {"stringUnit": {"state": "translated", "value": formatter(entry[lang])}}
        item = {"extractionState": "manual", "localizations": units}
        if entry.get("comment"):
            item["comment"] = entry["comment"]
        catalog["strings"][key] = item
    return xcode_json(catalog)


def xcode_key(key):
    """Xcode's order for catalog keys: case-insensitive, numbers by value (1, 10, 60, 300)."""
    return [(0, int(t), "") if t.isdigit() else (1, 0, t.casefold()) for t in re.findall(r"\d+|\D+", key)]


def xcode_json(value, indent=""):
    """JSON exactly as Xcode saves a string catalog, so that opening the project in Xcode
    rewrites nothing: " : " after keys, empty objects over two lines, no newline at the end."""
    if isinstance(value, dict):
        if not value:
            return "{\n\n" + indent + "}"
        inner = indent + "  "
        items = [inner + json.dumps(k, ensure_ascii=False) + " : " + xcode_json(value[k], inner)
                 for k in sorted(value, key=xcode_key)]
        return "{\n" + ",\n".join(items) + "\n" + indent + "}"
    if isinstance(value, list):
        if not value:
            return "[\n\n" + indent + "]"
        inner = indent + "  "
        return "[\n" + ",\n".join(inner + xcode_json(v, inner) for v in value) + "\n" + indent + "]"
    return json.dumps(value, ensure_ascii=False)


def info_plist_catalog(languages, info_plist):
    """The permission texts, plus the two bundle names Xcode adds from the build settings
    (otherwise Xcode adds them on every build and the file shows up as changed)."""
    text = xcstrings(languages, info_plist, lambda t: t)
    catalog = json.loads(text)
    project = (ROOT / "iOS/EVBatteryInspector.xcodeproj/project.pbxproj").read_text(encoding="utf-8")
    display = re.search(r'INFOPLIST_KEY_CFBundleDisplayName = "?([^";]+)"?;', project)
    extracted = {"CFBundleName": ("Bundle name", "EVBatteryInspector"),
                 "CFBundleDisplayName": ("Bundle display name", display.group(1) if display else None)}
    for key, (comment, value) in extracted.items():
        if key in catalog["strings"] or value is None:
            continue
        catalog["strings"][key] = {
            "comment": comment, "extractionState": "extracted_with_value",
            "localizations": {"en": {"stringUnit": {"state": "new", "value": value}}}}
    return xcode_json(catalog)


def swift(strings):
    lines = [
        "// Generated by Tools/i18n/generate.py from i18n/strings.json. Do not edit.",
        "import Foundation",
        "",
        "/// Every text the app shows, in the user's language.",
        "enum L {",
    ]
    for key in sorted(strings):
        name = camel(key)
        n = len(args_in(strings[key]["en"]))
        doc = strings[key]["en"].replace("\n", " ")
        lines.append(f"    /// {doc}")
        if n == 0:
            lines.append(f'    static var {name}: String {{ tr("{key}") }}')
        else:
            params = ", ".join(f"_ a{i}: Any" for i in range(n))
            values = ", ".join(f"a{i}" for i in range(n))
            lines.append(f'    static func {name}({params}) -> String {{ tr("{key}", {values}) }}')
    lines += [
        "",
        "    private static func tr(_ key: String, _ args: Any...) -> String {",
        "        let format = Bundle.main.localizedString(forKey: key, value: nil, table: nil)",
        "        if args.isEmpty { return format.replacingOccurrences(of: \"%%\", with: \"%\") }",
        "        return String(format: format, arguments: args.map { String(describing: $0) as NSString })",
        "    }",
        "}",
        "",
    ]
    return "\n".join(lines)


def kotlin(strings):
    lines = [
        "// Generated by Tools/i18n/generate.py from i18n/strings.json. Do not edit.",
        "package net.coraxx.evbatteryinspector.i18n",
        "",
        "import android.content.res.Resources",
        "import net.coraxx.evbatteryinspector.R",
        "",
        "/** Every text the app shows, in the user's language. Set [res] once at start. */",
        "object L {",
        "    /** Without resources (unit tests) a text is its key. */",
        "    @Volatile var res: Resources? = null",
        "",
    ]
    for key in sorted(strings):
        name = camel(key)
        rid = android_name(key)
        n = len(args_in(strings[key]["en"]))
        doc = strings[key]["en"].replace("\n", " ").replace("*/", "* /")
        lines.append(f"    /** {doc} */")
        if n == 0:
            lines.append(f'    val {name}: String get() = tr(R.string.{rid}, "{key}")')
        else:
            params = ", ".join(f"a{i}: Any" for i in range(n))
            values = ", ".join(f"a{i}" for i in range(n))
            lines.append(f'    fun {name}({params}): String = tr(R.string.{rid}, "{key}", {values})')
    lines += [
        "",
        "    private fun tr(id: Int, key: String, vararg args: Any): String {",
        "        val r = res ?: return if (args.isEmpty()) key else key + args.joinToString(\" \", \" \")",
        "        return if (args.isEmpty()) r.getString(id) else r.getString(id, *args.map { it.toString() }.toTypedArray())",
        "    }",
        "}",
        "",
    ]
    return "\n".join(lines)


def android(languages, strings):
    out = {}
    for lang in languages:
        rows = ['<?xml version="1.0" encoding="utf-8"?>',
                "<!-- Generated by Tools/i18n/generate.py from i18n/strings.json. Do not edit. -->",
                "<resources>"]
        if lang == "en":
            # The name is the same in every language.
            rows.append('    <string name="app_name" translatable="false">EV Battery</string>')
        for key in sorted(strings):
            entry = strings[key]
            if lang not in entry:
                continue
            has_args = bool(args_in(entry["en"]))
            attr = "" if has_args or "%" not in entry[lang] else ' formatted="false"'
            rows.append(f'    <string name="{android_name(key)}"{attr}>{android_text(entry[lang], has_args)}</string>')
        rows += ["</resources>", ""]
        folder = "values" if lang == "en" else ANDROID_FOLDER.get(lang, f"values-{lang}")
        out[ANDROID_RES / folder / "strings.xml"] = "\n".join(rows)
    return out


def main():
    check = "--check" in sys.argv
    languages, strings, info_plist = load()
    files = {
        IOS_DIR / "Localizable.xcstrings": xcstrings(languages, strings, ios_format),
        IOS_DIR / "InfoPlist.xcstrings": info_plist_catalog(languages, info_plist),
        IOS_DIR / "L.swift": swift(strings),
    }
    files[ANDROID_L] = kotlin(strings)
    files.update(android(languages, strings))
    stale = []
    for path, text in files.items():
        old = path.read_text(encoding="utf-8") if path.exists() else None
        if old != text:
            stale.append(str(path.relative_to(ROOT)))
            if not check:
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(text, encoding="utf-8")
    missing = {lang: sum(1 for e in strings.values() if lang not in e) for lang in languages}
    print(f"{len(strings)} texts, languages: " + ", ".join(
        f"{lang}" + (f" ({n} missing)" if n else "") for lang, n in missing.items()))
    if check and stale:
        sys.exit("Out of date, run Tools/i18n/generate.py:\n  " + "\n  ".join(stale))
    if not check:
        print(f"{len(stale)} files written.")


if __name__ == "__main__":
    main()
