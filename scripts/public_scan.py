"""Nothing private in the project (the "1 Check" workflow, and before a release).

The project is public, so no key, password or signing file may ever be in it. This looks at every
tracked file for the general shapes of such things. It names the file and the kind of thing found,
never the text itself.

    python scripts/public_scan.py              every tracked file

The signing keys are never in the project (a release is built on the owner's computer), so a key file
is always a finding.
"""
import re
import subprocess
import sys

ALLOW_KEY = False
KEY_FILES = re.compile(r"\.(keystore|jks|p12|pfx|pem|key)$", re.I)
SKIP = re.compile(r"\.(png|jpg|jpeg|webp|gif|ttf|otf|jar|bin|db|ts|mp4|ico|zip|gz)$", re.I)
PATTERNS = [
    ("a private key block", re.compile(r"-----BEGIN [A-Z ]*PRIVATE KEY-----")),
    ("an API key in an address", re.compile(r"api_?key=[0-9a-fA-F]{24,}")),
    ("a Google API key", re.compile(r"AIza[0-9A-Za-z_\-]{35}")),
    ("a GitHub token", re.compile(r"gh[opsu]_[A-Za-z0-9]{30,}")),
    ("a Cloudflare or bearer token", re.compile(r"Bearer [A-Za-z0-9_\-]{30,}")),
    ("a signing password in the build file", re.compile(r"(storePassword|keyPassword)\s*=\s*\"[^\"$]+\"")),
]

files = subprocess.run(["git", "ls-files"], capture_output=True, text=True, check=True).stdout.split("\n")
found = []
for f in filter(None, files):
    if KEY_FILES.search(f):
        if not ALLOW_KEY:
            found.append((f, "a signing or key file"))
        continue
    if SKIP.search(f) or f == "scripts/public_scan.py":
        continue
    try:
        text = open(f, encoding="utf-8", errors="ignore").read()
    except OSError:
        continue
    for what, pat in PATTERNS:
        if pat.search(text):
            found.append((f, what))

if found:
    print("Private things found (the text itself is not shown):")
    for f, what in found:
        print(f"  {f}: {what}")
    sys.exit(1)
print(f"Nothing private found in {len([f for f in files if f])} files.")
