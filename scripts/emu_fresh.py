"""Restarts the laptop's emulator when it has run an hour or more (owner, 20 Nov: it starts
lagging; restart it every hour), but only between pieces of work (owner, 21 Nov: a restart in the
middle of a check closed it). The checks only make sure it is running and say when it is due;
the restart itself is run by hand once the work in hand is finished.

    python scripts/emu_fresh.py          restart now if it has run an hour (between pieces of work)
    python scripts/emu_fresh.py --now    restart now whatever its age
    (from the checks: fresh(restart=False): start it if it is not running, and say if it is due)

Only the emulator is touched (never the TV). Its data stays: a restart is like switching it off
and on.
"""
import os
import subprocess
import sys
import time

AVD = "xtream_tv"
MAX_UP_S = 3600


def emulator_serial():
    out = subprocess.run(["adb", "devices"], capture_output=True, text=True).stdout
    found = [l.split()[0] for l in out.splitlines()[1:] if l.startswith("emulator-")]
    return found[0] if found else None


def uptime(serial):
    out = subprocess.run(["adb", "-s", serial, "shell", "cat", "/proc/uptime"], capture_output=True, text=True).stdout
    try:
        return float(out.split()[0])
    except (IndexError, ValueError):
        return None


def start():
    exe = os.path.join(os.environ["LOCALAPPDATA"], "Android", "Sdk", "emulator", "emulator.exe")
    log = open(os.path.join(os.environ.get("TEMP", "."), "emu.log"), "w")
    # No console window (owner, 23 Nov: a window opened on the screen), own process group; muted.
    flags = 0x08000000 | 0x00000200 if os.name == "nt" else 0
    subprocess.Popen([exe, "-avd", AVD, "-no-snapshot-save", "-no-audio"], stdout=log, stderr=log, creationflags=flags)


def wait_booted(limit_s=240):
    end = time.time() + limit_s
    while time.time() < end:
        serial = emulator_serial()
        if serial:
            got = subprocess.run(["adb", "-s", serial, "shell", "getprop", "sys.boot_completed"], capture_output=True, text=True).stdout.strip()
            if got == "1":
                time.sleep(5)  # the launcher settles
                return serial
        time.sleep(3)
    return None


def fresh(now=False, restart=True):
    """Makes sure an emulator is running; restarts it when due unless [restart] is False (a check in
    the middle of a piece of work); returns its serial (or None)."""
    serial = emulator_serial()
    up = uptime(serial) if serial else None
    if serial and not restart and not now:
        if up is not None and up >= MAX_UP_S:
            print("Emulator up %d min: restart it when this piece of work is finished (python scripts/emu_fresh.py)." % (up // 60))
        return serial
    if serial and up is not None and up < MAX_UP_S and not now:
        return serial
    if serial:
        print("Emulator up %d min: restarting it (it lags after an hour)." % ((up or 0) // 60))
        subprocess.run(["adb", "-s", serial, "emu", "kill"], capture_output=True)
        time.sleep(8)
    else:
        print("No emulator running: starting it.")
    start()
    serial = wait_booted()
    print("Emulator ready." if serial else "The emulator did not start within 4 minutes.")
    return serial


if __name__ == "__main__":
    sys.exit(0 if fresh("--now" in sys.argv) else 1)
