#!/usr/bin/env python3
"""Fetch the FF6 100% checklist data for the companion's Guide tab.

The guide is https://ffvi-perfect-run.web.app/, a fan project; its data.js holds the zones,
chests, hidden items, map dots and bestiary. This writes it as plain JSON to
build/guide/assets/guide.json, which the Gradle build adds to the APK's assets so the Guide tab
works offline. Like the other prepared assets, nothing of it is committed (build/ is ignored).
"""

import json
from pathlib import Path
import re
import sys
import urllib.request

ROOT = Path(__file__).resolve().parents[1]
SOURCE = "https://ffvi-perfect-run.web.app/data.js"
OUTPUT = ROOT / "build/guide/assets/guide.json"
# Only what the Guide tab shows; the site's image links and credits stay behind.
ZONE_KEYS = ("id", "world", "name", "story", "ponr", "oneTime", "isVeldt", "mapDot", "mapDots", "recruits",
             "espers", "lores", "chestNote", "hiddenNote", "chests", "hidden", "enemies")
ENEMY_KEYS = ("n", "name", "boss", "missable", "area", "region", "lore", "note")


def to_json(script):
    """data.js is `window.GUIDE_DATA = {...};` with trailing commas; return the object."""
    body = script[script.index("{"):script.rindex("}") + 1]
    return json.loads(re.sub(r",(\s*[}\]])", r"\1", body))


def slim(data):
    zones = []
    for z in data["zones"]:
        zone = {k: z[k] for k in ZONE_KEYS if z.get(k) is not None}
        zone["enemies"] = [{k: e[k] for k in ENEMY_KEYS if e.get(k) is not None} for e in z["enemies"]]
        zones.append(zone)
    return {"bestiaryTotal": data["meta"]["bestiaryTotal"], "targets": data["targets"], "zones": zones}


def main():
    with urllib.request.urlopen(SOURCE, timeout=60) as response:
        guide = slim(to_json(response.read().decode("utf-8")))
    zones = guide["zones"]
    if len(zones) < 30 or not all(z.get("id") and z.get("name") for z in zones):
        sys.exit(f"{SOURCE} did not look like the guide's data ({len(zones)} zones)")
    OUTPUT.parent.mkdir(parents=True, exist_ok=True)
    OUTPUT.write_text(json.dumps(guide, ensure_ascii=False, separators=(",", ":")), encoding="utf-8")
    enemies = sum(len(z["enemies"]) for z in zones)
    print(f"{len(zones)} zones, {enemies} bestiary entries -> {OUTPUT.relative_to(ROOT)}")


if __name__ == "__main__":
    assert to_json('window.X = {"a": [1, 2,], "b": {"c": 3,},};') == {"a": [1, 2], "b": {"c": 3}}
    main()
