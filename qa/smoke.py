#!/usr/bin/env python3
"""Runs the built APK on a connected emulator and fails on any crash or freeze.

Usage: python3 qa/smoke.py path/to/app-debug.apk [output_dir]

Every stage runs even if an earlier one failed, so one run shows all problems.
Note: `uiautomator dump` switches other accessibility services off while it runs,
so it is only used in the stages before Dive's own service is turned on.
"""
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path

PKG = "com.vardan.dive"
ACTIVITY = f"{PKG}/.MainActivity"
SERVICE = f"{PKG}/{PKG}.AgentService"
APK = sys.argv[1]
OUT = Path(sys.argv[2] if len(sys.argv) > 2 else "qa-out")
OUT.mkdir(parents=True, exist_ok=True)

results = []
shot_no = 0


def adb(*args, timeout=60):
    try:
        p = subprocess.run(["adb", *args], capture_output=True, text=True, errors="replace", timeout=timeout)
        return (p.stdout + p.stderr).strip()
    except subprocess.TimeoutExpired:
        return "TIMEOUT"


def sh(cmd, timeout=60):
    return adb("shell", cmd, timeout=timeout)


def until(check, timeout=15, every=0.4):
    end = time.time() + timeout
    while time.time() < end:
        value = check()
        if value:
            return value
        time.sleep(every)
    return None


def shot(name):
    global shot_no
    shot_no += 1
    with open(OUT / f"{shot_no:02d}-{name}.png", "wb") as f:
        subprocess.run(["adb", "exec-out", "screencap", "-p"], stdout=f, timeout=30)


def pid():
    return sh(f"pidof {PKG}")


def crashes():
    """Crash and freeze reports for Dive since the logs were last cleared."""
    text = adb("logcat", "-b", "crash", "-d")
    blocks = [b for b in re.split(r"(?=.*FATAL EXCEPTION|.*\*\*\* \*\*\*)", text) if PKG in b and "shell-induced crash" not in b]  # forced by the last stage
    anr = [l for l in adb("logcat", "-d", "-s", "ActivityManager:E").splitlines() if f"ANR in {PKG}" in l]
    return "\n".join(blocks + anr).strip()


def clear_logs():
    adb("logcat", "-b", "all", "-c")


def stage(name):
    def wrap(fn):
        print(f"\n=== {name}", flush=True)
        clear_logs()
        problem = ""
        try:
            problem = fn() or ""
        except Exception as e:  # keep going: later stages are still useful
            problem = f"test script error: {type(e).__name__}: {e}"
        time.sleep(1.5)  # crashes on background threads land slightly later
        crash = crashes()
        try:
            shot(re.sub(r"\W+", "-", name.lower()).strip("-"))
        except Exception as e:
            print("screenshot failed:", e)
        with open(OUT / "logcat.txt", "a", encoding="utf-8") as f:
            f.write(f"\n\n######## {name}\n" + adb("logcat", "-d", "-v", "time"))
        if crash:
            problem = (problem + "\n" + crash).strip()
        results.append((name, problem))
        print(("FAIL\n" + problem) if problem else "ok", flush=True)
        return fn
    return wrap


def launch():
    out = sh(f"am start -W -n {ACTIVITY}")
    if not until(pid, 10):
        return f"app is not running after launch: {out}"
    time.sleep(2)
    if not pid():
        return "app closed itself after launch"


def nodes():
    for _ in range(3):
        sh("rm -f /sdcard/ui.xml; uiautomator dump /sdcard/ui.xml", timeout=40)
        text = sh("cat /sdcard/ui.xml")
        start = text.find("<?xml")
        if start >= 0:
            try:
                return [dict(n.attrib) for n in ET.fromstring(text[start:]).iter("node")]
            except ET.ParseError:
                pass
        time.sleep(1)
    return []


def center(node):
    l, t, r, b = map(int, re.findall(r"\d+", node.get("bounds")))
    return (l + r) // 2, (t + b) // 2


def on_screen(text):
    return next((n for n in nodes() if text.lower() in n.get("text", "").lower()), None)


def size():
    w, h = re.findall(r"(\d+)x(\d+)", sh("wm size"))[-1]
    return int(w), int(h)


def swipe_up():
    w, h = size()
    sh(f"input swipe {w // 2} {int(h * .75)} {w // 2} {int(h * .35)} 250")


def scroll_to(text, tries=9):
    for _ in range(tries):
        n = on_screen(text)
        if n is not None:
            return n
        swipe_up()
    return None


def tap(node):
    x, y = center(node)
    sh(f"input tap {x} {y}")


def overlay_frame():
    """Frame of Dive's floating bar, read from the window manager."""
    for block in re.split(r"(?=Window #\d+ Window\{)", sh("dumpsys window windows")):
        if PKG in block and "MainActivity" not in block and re.search(r"ACCESSIBILITY_OVERLAY|ty=2032", block):
            m = re.search(r"(?<![A-Za-z])(?:mF|f)rame=\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]", block)
            if m:
                return tuple(map(int, m.groups()))
    return None


def density():
    return int(re.findall(r"\d+", sh("wm density"))[-1]) / 160


def tap_bar(index_from_right):
    """Buttons on the bar, from the right: 0 hide, 1 stop, 2 keyboard, 3 mic."""
    frame = overlay_frame()
    if not frame:
        raise RuntimeError("floating bar is not on screen")
    d = density()
    x = frame[2] - int((4 + 21 + 42 * index_from_right) * d)
    y = frame[1] + int(26 * d)
    sh(f"input tap {x} {y}")


def set_service(on):
    if on:
        sh(f"settings put secure enabled_accessibility_services {SERVICE}")
        sh("settings put secure accessibility_enabled 1")
    else:
        sh("settings delete secure enabled_accessibility_services")
        sh("settings put secure accessibility_enabled 0")


def input_open():
    """The bar is about 50-72dp tall on its own and over 80dp with the typing row open."""
    frame = overlay_frame()
    return bool(frame) and (frame[3] - frame[1]) / density() > 80


def type_command(words):
    if not input_open():
        tap_bar(2)
        if not until(input_open, 8):
            raise RuntimeError("typing row did not open")
    time.sleep(1.5)  # let the keyboard attach
    sh("input text '" + words.replace(" ", "%s") + "'")
    time.sleep(.5)
    sh("input keyevent KEYCODE_ENTER")


api = sh("getprop ro.build.version.sdk")
print(f"Android API {api}")


@stage("install")
def _():
    out = adb("install", "-r", APK, timeout=180)
    if "Success" not in out:
        return out


@stage("first launch")
def _():
    return launch()


@stage("home screen shows")
def _():
    if on_screen("Dive") is None or on_screen("Fix next step") is None:
        return "home screen text not found"


@stage("scroll through every section")
def _():
    missing = [t for t in ("AI", "Behaviour", "Protected apps", "Try it") if scroll_to(t) is None]
    if missing:
        return f"sections not found: {missing}"


@stage("type a key, switch provider, test a bad key")
def _():
    sh(f"am force-stop {PKG}")
    launch()
    for label in ("Gemini", "Claude"):
        n = scroll_to(label)
        if n is None:
            return f"{label} switch not found"
        tap(n)
    n = scroll_to("Claude API key")
    if n is None:
        return "key label not found"
    x, y = center(n)
    sh(f"input tap {x} {y + int(38 * density())}")
    time.sleep(1)
    sh("input text not-a-real-key")
    sh("input keyevent KEYCODE_BACK")
    n = scroll_to("Test key")
    if n is None:
        return "Test key button not found"
    tap(n)
    if not until(lambda: on_screen("key failed"), 40):
        return "no result shown for a bad key"


@stage("run without accessibility access")
def _():
    n = scroll_to("Run")
    while n is not None and n.get("text") != "Run":
        swipe_up()
        n = next((x for x in nodes() if x.get("text") == "Run"), None)
    if n is None:
        return "Run button not found"
    tap(n)
    time.sleep(1)


@stage("rotate and come back")
def _():
    launch()
    sh("settings put system accelerometer_rotation 0")
    for r in (1, 0):
        sh(f"settings put system user_rotation {r}")
        time.sleep(1.5)
    sh("input keyevent KEYCODE_HOME")
    time.sleep(1)
    return launch()


@stage("permission dialog, deny")
def _():
    sh(f"am force-stop {PKG}")
    launch()
    n = scroll_to("Allow")
    if n is None:
        return "Allow button not found"
    tap(n)
    time.sleep(2)
    n = on_screen("Don’t allow") or on_screen("Don't allow") or on_screen("Deny")
    if n is not None:
        tap(n)


@stage("turn on accessibility, floating bar appears")
def _():
    launch()
    set_service(True)
    if not until(overlay_frame, 20):
        return "floating bar did not appear"


@stage("home screen with the service on")
def _():
    return launch()


@stage("bar: mic without permission")
def _():
    sh(f"pm revoke {PKG} android.permission.RECORD_AUDIO")
    if not until(overlay_frame, 20):
        return "floating bar did not come back"
    tap_bar(3)
    time.sleep(3)


@stage("bar: mic with permission")
def _():
    sh("input keyevent KEYCODE_HOME")
    for p in ("RECORD_AUDIO", "READ_CALENDAR", "WRITE_CALENDAR"):
        sh(f"pm grant {PKG} android.permission.{p}")
    if not until(overlay_frame, 20):
        return "floating bar is gone"
    tap_bar(3)
    time.sleep(6)
    tap_bar(1)


@stage("bar: type a simple command")
def _():
    type_command("open settings")
    if not until(lambda: "com.android.settings" in sh("dumpsys activity activities | grep -i ResumedActivity"), 20):
        return "Settings did not open"


@stage("bar: type a command that needs the AI, bad key")
def _():
    sh("input keyevent KEYCODE_HOME")
    time.sleep(1)
    type_command("tell me what is on this screen")
    time.sleep(12)


@stage("bar: stop, hide, reopen")
def _():
    for i in (1, 0, 2, 2):
        tap_bar(i)
        time.sleep(.8)


@stage("turn service off mid-command and on again")
def _():
    type_command("scroll down and read everything")
    set_service(False)
    time.sleep(2)
    set_service(True)
    if not until(overlay_frame, 20):
        return "floating bar did not come back"


@stage("random taps in the app")
def _():
    set_service(False)
    launch()
    out = sh(f"monkey -p {PKG} -s 42 --throttle 40 --pct-syskeys 0 --pct-appswitch 5 400", timeout=180)
    if "CRASH" in out or "NOT RESPONDING" in out:
        return "\n".join(out.splitlines()[-30:])


@stage("crash report screen")
def _():
    launch()
    sh(f"am crash {PKG}")
    if not until(lambda: "last-crash.txt" in sh(f"run-as {PKG} ls files"), 15):
        return "crash report was not saved"
    sh(f"am force-stop {PKG}")
    launch()
    if on_screen("Dive crashed last time") is None:
        return "crash report was not shown"
    tap(on_screen("Open Dive"))
    time.sleep(1)
    if on_screen("Setup") is None and on_screen("step") is None:
        return "normal screen did not open after the report"


failed = [(n, p) for n, p in results if p]
summary = [f"Android API {api}: {len(results) - len(failed)}/{len(results)} stages passed"]
summary += [f"{'FAIL' if p else 'ok  '} {n}" for n, p in results]
print("\n" + "\n".join(summary))
(OUT / "summary.txt").write_text(
    "\n".join(summary) + "".join(f"\n\n--- {n}\n{p}" for n, p in failed) + "\n", encoding="utf-8")
sys.exit(1 if failed else 0)
