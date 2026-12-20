#!/usr/bin/env python3
"""Prints how many unit tests ran, class by class, from Gradle's XML results, so the build log shows that they really ran."""
import glob
import sys
import xml.etree.ElementTree as ET

folder = sys.argv[1]
files = sorted(glob.glob(folder + "/*.xml"))
if not files:
    print("No unit test results were found in " + folder)
    sys.exit(1)

rows = []
for path in files:
    root = ET.parse(path).getroot()
    rows.append((
        root.get("name", path),
        int(root.get("tests", "0")),
        int(root.get("failures", "0")),
        int(root.get("errors", "0")),
        int(root.get("skipped", "0")),
    ))

print("### Unit tests")
print("| class | tests | failed | errors | skipped |")
print("| --- | --- | --- | --- | --- |")
for name, tests, failures, errors, skipped in rows:
    print("| %s | %d | %d | %d | %d |" % (name.rsplit(".", 1)[-1], tests, failures, errors, skipped))
totals = [sum(row[i] for row in rows) for i in (1, 2, 3, 4)]
print("| **total** | **%d** | **%d** | **%d** | **%d** |" % tuple(totals))
