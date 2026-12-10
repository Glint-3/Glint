"""Glint 3.0's signing key: made once, on the owner's computer, and copied to a safe place.

    python scripts/make_key.py make            makes app/glint.keystore and writes its password into local.properties
    python scripts/make_key.py copy <folder>   puts a copy of the key and its password in <folder> (a USB stick, a cloud folder)
    python scripts/make_key.py check           says whether the key is there and whose it is (nothing secret is shown)

The password is made here at random and is never printed. Whoever has the key file and the password can publish
an update every Glint 3.0 TV will accept, and without them no update can ever be made: keep two copies in two
places, and never put either in the project (Git ignores both).
"""
import os
import secrets
import shutil
import string
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
KEY = os.path.join(ROOT, "app", "glint.keystore")
PROPS = os.path.join(ROOT, "local.properties")
ALIAS = "glint"
NAMES = ("GLINT3_STORE_PASSWORD", "GLINT3_KEY_ALIAS", "GLINT3_KEY_PASSWORD")


def props():
    out = {}
    if os.path.exists(PROPS):
        for line in open(PROPS, encoding="utf-8"):
            if "=" in line and not line.lstrip().startswith("#"):
                k, v = line.rstrip("\n").split("=", 1)
                out[k.strip()] = v
    return out


def keytool(args, password):
    env = dict(os.environ, GLINT_KEY_PW=password)
    return subprocess.run(["keytool"] + args, env=env, capture_output=True, text=True)


def make():
    if os.path.exists(KEY):
        sys.exit("The key is already there (app/glint.keystore). Nothing was changed: a second key would lock every TV out of updates.")
    if any(n in props() for n in NAMES):
        sys.exit("local.properties already has a password for this key but the key file is missing. Put the key file back from a copy; nothing was changed.")
    letters = string.ascii_letters + string.digits
    password = "".join(secrets.choice(letters) for _ in range(40))
    r = keytool(["-genkeypair", "-keystore", KEY, "-storetype", "PKCS12", "-alias", ALIAS, "-keyalg", "RSA", "-keysize", "4096",
                 "-validity", "18250", "-dname", "CN=Glint", "-storepass:env", "GLINT_KEY_PW", "-keypass:env", "GLINT_KEY_PW"], password)
    if r.returncode != 0 or not os.path.exists(KEY):
        sys.exit("The key could not be made: " + (r.stderr or r.stdout).strip().splitlines()[-1])
    with open(PROPS, "a", encoding="utf-8") as f:
        f.write("\n# Glint 3.0's signing key (scripts/make_key.py). Never share, never commit.\n")
        f.write(f"GLINT3_STORE_PASSWORD={password}\nGLINT3_KEY_ALIAS={ALIAS}\nGLINT3_KEY_PASSWORD={password}\n")
    print("The key is made: app/glint.keystore, its password in local.properties (not shown).")
    print("Now put two copies in two safe places:  python scripts/make_key.py copy <folder>")
    check()


def copy(folder):
    p = props()
    if not os.path.exists(KEY) or NAMES[0] not in p:
        sys.exit("There is no key to copy yet (python scripts/make_key.py make).")
    inside = os.path.abspath(folder).lower().startswith(ROOT.lower() + os.sep) or os.path.abspath(folder).lower() == ROOT.lower()
    if inside:
        sys.exit("Not inside the project: it is public. Choose a USB stick or a private folder.")
    os.makedirs(folder, exist_ok=True)
    shutil.copy2(KEY, os.path.join(folder, "glint.keystore"))
    with open(os.path.join(folder, "glint-key-password.txt"), "w", encoding="utf-8") as f:
        f.write("Glint 3.0 signing key. Keep with glint.keystore. Never share.\n\n")
        f.write("To use on another computer: put glint.keystore in the project's app folder and add these lines to local.properties:\n\n")
        for n in NAMES:
            f.write(f"{n}={p[n]}\n")
    print(f"Copied the key and its password to {os.path.abspath(folder)} (glint.keystore, glint-key-password.txt).")


def check():
    p = props()
    if not os.path.exists(KEY):
        print("No key yet: app/glint.keystore is not there."); return 1
    if NAMES[0] not in p:
        print("The key file is there but its password is not in local.properties."); return 1
    r = keytool(["-list", "-v", "-keystore", KEY, "-alias", p.get(NAMES[1], ALIAS), "-storepass:env", "GLINT_KEY_PW"], p[NAMES[0]])
    if r.returncode != 0:
        print("The password in local.properties does not open the key."); return 1
    keep = [l.strip() for l in r.stdout.splitlines() if l.strip().startswith(("Owner:", "Valid from:", "SHA256:"))]
    print("The key opens with the stored password.")
    for l in keep:
        print("  " + l)
    return 0


if __name__ == "__main__":
    a = sys.argv[1:]
    if a[:1] == ["make"]:
        make()
    elif a[:1] == ["copy"] and len(a) == 2:
        copy(a[1])
    elif a[:1] == ["check"]:
        sys.exit(check())
    else:
        print(__doc__)
