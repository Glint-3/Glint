"""Builds a Glint release on the owner's computer (owner, 10 Dec: the signing key never goes to GitHub).

    python scripts/release.py 3.0.0            checks, builds and signs; the files land in release-out/3.0.0/
    python scripts/release.py 3.0.0 --dry      the same without the rule that everything is committed and on Main

Only on the owner's word "release". It refuses when: the app's version is another one, something private is in
the project, a check or a unit test fails, the tree has uncommitted changes or is not Main (without --dry), or
the built file is not app.glint.tv signed with Glint's own key.

What it leaves in release-out/<version>/ (ignored by Git):
    Glint-<version>.apk     the app the TVs install
    glint-release.json      the small file the second update source reads (x1)
    release-notes.md        that version's "What's New" from CHANGELOG.md
    PUBLISH.txt             the tag and the title to give the release on GitHub (Updates.kt reads them)
"""
import glob
import json
import os
import re
import shutil
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
REPO = "Glint-3/Glint"
APP_ID = "app.glint.tv"


def run(cmd, **kw):
    return subprocess.run(cmd, cwd=ROOT, capture_output=True, text=True, **kw)


def stop(why):
    sys.exit("Nothing was released. " + why)


def step(name):
    print(f"- {name} ...", flush=True)


def build_tool(name):
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or os.path.join(os.environ.get("LOCALAPPDATA", ""), "Android", "Sdk")
    found = sorted(glob.glob(os.path.join(sdk, "build-tools", "*", name + "*")))
    if not found:
        stop(f"Android's {name} was not found (build-tools).")
    return found[-1]


def next_build():
    """One above the highest build-N tag on GitHub, never below 1001 (above every 2.x build on the TVs)."""
    r = run(["git", "ls-remote", "--tags", "origin", "build-*"])
    if r.returncode != 0:
        stop("GitHub could not be asked for the earlier releases (no internet?).")
    seen = [int(n) for n in re.findall(r"refs/tags/build-(\d+)", r.stdout)]
    return max(seen + [1000]) + 1


def main():
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    dry = "--dry" in sys.argv
    if len(args) != 1 or not re.fullmatch(r"\d+\.\d+\.\d+", args[0]):
        print(__doc__); sys.exit(1)
    version = args[0]

    step("the version")
    have = re.search(r'versionName = "([^"]+)"', open(os.path.join(ROOT, "app", "build.gradle.kts"), encoding="utf-8").read()).group(1)
    if have != version:
        stop(f"The app says version {have}, not {version}.")
    notes = run([sys.executable, "scripts/whats_new.py", version])
    # whats_new.py answers "Not released yet..." for a version CHANGELOG.md does not have: fine for a trial only.
    if notes.returncode != 0 or not notes.stdout.strip() or (not dry and notes.stdout.lstrip().startswith("Not released yet")):
        stop(f"CHANGELOG.md has no \"What's New\" for {version}.")

    if not dry:
        step("everything committed, on Main")
        if run(["git", "status", "--porcelain"]).stdout.strip():
            stop("There are changes that are not committed.")
        branch = run(["git", "rev-parse", "--abbrev-ref", "HEAD"]).stdout.strip()
        if branch != "Main":
            stop(f"This is the branch {branch}; a release is made from Main.")
        # The released app is the code everyone can read: Main here is Main on GitHub.
        if run(["git", "fetch", "origin", "Main"]).returncode != 0:
            stop("GitHub could not be reached to compare Main.")
        if run(["git", "rev-parse", "HEAD"]).stdout.strip() != run(["git", "rev-parse", "origin/Main"]).stdout.strip():
            stop("Main on this computer is not the Main on GitHub (push first).")

    step("the key")
    key = run([sys.executable, "scripts/make_key.py", "check"])
    key_print = re.search(r"SHA256:\s*([0-9A-Fa-f:]{95})", key.stdout)
    if key.returncode != 0 or not key_print:
        stop("Glint's signing key is not ready on this computer (python scripts/make_key.py check).")
    key_print = key_print.group(1).replace(":", "").lower()

    step("nothing private, the highlight rule")
    for check in (["scripts/public_scan.py"], ["scripts/check_focus.py"]):
        r = run([sys.executable] + check)
        if r.returncode != 0:
            stop(f"{check[0]} failed:\n{(r.stdout + r.stderr)[-1500:]}")

    gradlew = os.path.join(ROOT, "gradlew.bat" if os.name == "nt" else "gradlew")
    step("the unit tests")
    r = run([gradlew, "testDebugUnitTest", "-PglintTest=1", "-q"])
    if r.returncode != 0:
        stop("A unit test failed:\n" + (r.stdout + r.stderr)[-1500:])

    build = next_build()
    whats_new = open(os.path.join(ROOT, "app", "src", "main", "java", "com", "osama", "xtreamtv", "WhatsNew.kt"), encoding="utf-8").read()
    if f"Note({build}," not in whats_new:
        stop(f"WhatsNew.kt has no line for build {build}: people would see no \"What's new\" after the update.")
    step(f"building build {build}")
    out_dir = os.path.join(ROOT, "app", "build", "outputs", "apk", "release")
    shutil.rmtree(out_dir, ignore_errors=True)
    r = run([gradlew, "assembleRelease", f"-PbuildNumber={build}", "-q"])
    built = glob.glob(os.path.join(out_dir, "*.apk"))
    if r.returncode != 0 or len(built) != 1:
        stop("The build failed:\n" + (r.stdout + r.stderr)[-1500:])

    step("the built file is Glint, signed with Glint's key")
    badge = subprocess.run([build_tool("aapt2"), "dump", "badging", built[0]], capture_output=True, text=True).stdout
    m = re.search(r"package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'", badge)
    if not m or m.group(1) != APP_ID or m.group(2) != str(build) or m.group(3) != version:
        stop(f"The built file is not {APP_ID} {version} build {build}: {m.groups() if m else 'unreadable'}.")
    signer = build_tool("apksigner")
    verify = subprocess.run([signer, "verify", "--print-certs", built[0]], capture_output=True, text=True, shell=os.name == "nt")
    signed_by = re.findall(r"certificate SHA-256 digest:\s*([0-9a-fA-F]{64})", verify.stdout)
    # The very key on this computer, by its fingerprint (a name alone could be any key called Glint), and one signer only.
    if verify.returncode != 0 or [s.lower() for s in signed_by] != [key_print]:
        stop("The built file is not signed with Glint's key.")

    folder = os.path.join(ROOT, "release-out", version)
    shutil.rmtree(folder, ignore_errors=True)
    os.makedirs(folder)
    apk = f"Glint-{version}.apk"
    shutil.copy2(built[0], os.path.join(folder, apk))
    # The same file under a name that never changes: releases/latest/download/Glint.apk is always the newest
    # (the address a short download code points at).
    shutil.copy2(built[0], os.path.join(folder, "Glint.apk"))
    open(os.path.join(folder, "release-notes.md"), "w", encoding="utf-8").write(notes.stdout)
    tag, title = f"build-{build}", f"Version {version} (build {build})"
    json.dump({"tag_name": tag, "name": title, "body": notes.stdout,
               "assets": [{"name": apk, "size": os.path.getsize(os.path.join(folder, apk)),
                           "browser_download_url": f"https://github.com/{REPO}/releases/download/{tag}/{apk}"}]},
              open(os.path.join(folder, "glint-release.json"), "w", encoding="utf-8"))
    open(os.path.join(folder, "PUBLISH.txt"), "w", encoding="utf-8").write(
        f"The release on GitHub ({REPO}, Releases, Draft a new release):\n\n"
        f"  Tag:    {tag}   (new, on Main)\n  Title:  {title}\n  Text:   the lines of release-notes.md\n"
        f"  Files:  {apk}, Glint.apk (the same file) and glint-release.json\n  Set as the latest release.\n\n"
        "Glint's update check reads the tag and the title exactly as written here.\n")
    print(f"\nReady: release-out/{version}/  ({apk}, {os.path.getsize(os.path.join(folder, apk)) // 1024 // 1024} MB, build {build})")
    print("Not published: see PUBLISH.txt in that folder.")


if __name__ == "__main__":
    main()
