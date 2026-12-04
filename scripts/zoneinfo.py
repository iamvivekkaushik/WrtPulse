#!/usr/bin/env python3
"""Writes app/src/main/java/com/vivekkaushik/wrtpulse/ops/ZoneData.kt: the zonename -> POSIX TZ
table System > Time writes to system.@system[0].zonename and .timezone, read from a tzdata
install. Never edit the table by hand; re-run this when tzdata changes:

    python3 scripts/zoneinfo.py [ZONEINFO_DIR]        # default /usr/share/zoneinfo

What goes in, and why:

- Names: what LuCI's timezone list offers, so a zonename LuCI wrote is found and one this app
  writes is one LuCI knows. That is every zone.tab entry, Etc/GMT and Etc/GMT-14..+12
  (LuCI's build/zoneinfo2ucode.pl adds those by hand), and bare UTC (LuCI's system.js adds it).
- POSIX string: the footer of the zone's TZif file, the line after the last-but-one newline,
  which is what LuCI's script reads too and what musl on the router parses from /tmp/TZ.
- UTC: OpenWrt's own pair, zonename 'UTC' with timezone 'GMT0'. config_generate writes it on
  first boot, /etc/init.d/system falls back to it, and LuCI writes zonename 'UTC' and leaves
  timezone to that fallback. tzdata's own Etc/UTC footer is 'UTC0'; the two mean the same
  clock, and writing tzdata's would show every stock router as differing from its own default.
- Aliases: tzdata.zi's Link lines, so a phone that reports Asia/Calcutta, US/Eastern or
  Etc/UTC maps onto a name in the table. A name that is itself in the table is never an alias
  (11 zone.tab names are links in tzdata, e.g. Europe/Bratislava; they stay names).

Anything that does not resolve stops the script rather than writing a partial table.
"""

import os
import sys

ZONEINFO = sys.argv[1] if len(sys.argv) > 1 else "/usr/share/zoneinfo"
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(ROOT, "app/src/main/java/com/vivekkaushik/wrtpulse/ops/ZoneData.kt")

# OpenWrt's UTC, as config_generate writes it (see the docstring).
UTC_NAME, UTC_POSIX = "UTC", "GMT0"


def die(message):
    sys.exit("zoneinfo.py: " + message)


def read_zi(path):
    """tzdata.zi -> (version, zone names, {link name: target})."""
    version, zones, links = None, set(), {}
    with open(path, encoding="utf-8") as f:
        for line in f:
            if line.startswith("# version "):
                version = line.split()[2]
            fields = line.split()
            if not fields:
                continue
            if fields[0] == "Z":
                zones.add(fields[1])
            elif fields[0] == "L":
                links[fields[2]] = fields[1]
    if not version:
        die(path + " names no version")
    return version, zones, links


def read_zone_tab(path):
    names = []
    with open(path, encoding="utf-8") as f:
        for line in f:
            if line.startswith("#") or not line.strip():
                continue
            names.append(line.split("\t")[2].strip())
    return names


def footer(name):
    """The POSIX TZ string a TZif file ends with: '\\n<footer>\\n' after the binary data."""
    path = os.path.join(ZONEINFO, name)
    with open(path, "rb") as f:
        data = f.read()
    if data[:4] != b"TZif" or data[4:5] < b"2":
        die(name + ": not a TZif v2+ file, so it carries no POSIX footer")
    body = data.rstrip(b"\n")
    tz = body[body.rfind(b"\n") + 1:].decode("ascii")
    if not tz or any(c.isspace() for c in tz):
        die(name + ": unreadable footer " + repr(tz))
    return tz


def resolve(name, zones, links):
    """Follows Link lines to the Zone that has a file of its own."""
    seen = []
    while name not in zones:
        if name not in links or name in seen:
            die("cannot resolve " + name)
        seen.append(name)
        name = links[name]
    return name


def main():
    version, zones, links = read_zi(os.path.join(ZONEINFO, "tzdata.zi"))
    listed = read_zone_tab(os.path.join(ZONEINFO, "zone.tab"))
    etc_gmt = sorted(z for z in zones if z == "Etc/GMT" or z.startswith("Etc/GMT+") or z.startswith("Etc/GMT-"))
    if len(etc_gmt) != 27:
        die("expected Etc/GMT and Etc/GMT-14..+12, found %d" % len(etc_gmt))

    table = {UTC_NAME: UTC_POSIX}
    for name in listed + etc_gmt:
        table[name] = footer(resolve(name, zones, links))

    # Every other name tzdata knows, mapped to the table entry it stands for: the first name
    # along its chain of links that is in the table, or the entry for the Zone it ends at.
    by_zone = {name: name for name in table if name in zones}
    for name in sorted(table):
        if name != UTC_NAME:
            by_zone.setdefault(resolve(name, zones, links), name)
    by_zone["Etc/UTC"] = UTC_NAME
    aliases = {}
    for name in sorted(set(links) | zones):
        if name in table or name == "Factory":
            continue
        step, target = name, None
        while target is None:
            if step in table:
                target = step
            elif step in zones:
                target = by_zone.get(step) or die(name + " ends at " + step + ", which nothing in the table stands for")
            else:
                step = links[step]
        aliases[name] = target

    for name, tz in table.items():
        if "\\" in tz or '"' in tz or "$" in tz:
            die(name + ": footer would need escaping in Kotlin: " + tz)

    lines = [
        "// Generated by scripts/zoneinfo.py from tzdata %s (%s). Do not edit by hand:" % (version, ZONEINFO),
        "// re-run the script when tzdata changes.",
        "package com.vivekkaushik.wrtpulse.ops",
        "",
        "/** The zone table [TimeZones] reads: names as LuCI offers them, POSIX strings from tzdata. */",
        "internal object ZoneData {",
        "",
        "    /** The tzdata release the strings below were read from. */",
        '    const val TZDATA = "%s"' % version,
        "",
        "    /** `zonename timezone`, one per line: what `system.@system[0]` gets for each name. */",
        "    const val ZONES =",
    ]
    names = sorted(table)
    for i, name in enumerate(names):
        lines.append('        "%s %s\\n"%s' % (name, table[name], " +" if i < len(names) - 1 else ""))
    lines += [
        "",
        "    /** `alias zonename`, one per line: every other name tzdata knows, and the entry it is. */",
        "    const val ALIASES =",
    ]
    names = sorted(aliases)
    for i, name in enumerate(names):
        lines.append('        "%s %s\\n"%s' % (name, aliases[name], " +" if i < len(names) - 1 else ""))
    lines += ["}", ""]

    with open(OUT, "w", encoding="utf-8") as f:
        f.write("\n".join(lines))
    print("tzdata %s: %d zones, %d aliases -> %s" % (version, len(table), len(aliases), os.path.relpath(OUT, ROOT)))


main()
