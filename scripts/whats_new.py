"""Prints one version's "What's New" from CHANGELOG.md (the "4 Release" workflow uses it as the release's text).

    python scripts/whats_new.py 3.0.0
"""
import re
import sys

version = sys.argv[1]
text = open("CHANGELOG.md", encoding="utf-8").read()
m = re.search(r"^## Glint " + re.escape(version) + r"\s*\n(.*?)(?=^## |\Z)", text, re.S | re.M)
if not m or not m.group(1).strip():
    print(f"CHANGELOG.md has no notes for Glint {version}.", file=sys.stderr)
    sys.exit(1)
print(m.group(1).strip())
